use mpeg2ts::es::{StreamId, StreamType};
use mpeg2ts::pes::PesHeader;
use mpeg2ts::time::{ClockReference, Timestamp};
use mpeg2ts::ts::payload::{Bytes, Pat, Pes, Pmt};
use mpeg2ts::ts::{
    AdaptationField, ContinuityCounter, EsInfo, Pid, ProgramAssociation,
    TransportScramblingControl, TsHeader, TsPacket, TsPacketWriter, TsPayload, VersionNumber,
    WriteTsPacket,
};
use std::io::Write;

const PROGRAM_NUMBER: u16 = 1;
const TRANSPORT_STREAM_ID: u16 = 1;
const PMT_PID: u16 = 0x0100;
const VIDEO_PID: u16 = 0x0101;
const VIDEO_STREAM_ID: u8 = StreamId::VIDEO_MIN;
const TS_PAYLOAD_BYTES: usize = 184;
const PES_HEADER_WITH_PTS_BYTES: usize = 14;
const PES_HEADER_WITHOUT_PTS_BYTES: usize = 9;
const PCR_ADAPTATION_FIELD_BYTES: usize = 8;

pub(crate) struct MpegTsMuxer {
    base_pts_us: Option<u64>,
    video_continuity: ContinuityCounter,
}

impl MpegTsMuxer {
    pub(crate) fn new() -> Self {
        Self {
            base_pts_us: None,
            video_continuity: ContinuityCounter::new(),
        }
    }

    pub(crate) fn write_program_tables<W: Write>(&self, writer: &mut W) -> Result<(), String> {
        let pat = TsPacket {
            header: TsHeader {
                transport_error_indicator: false,
                transport_priority: false,
                pid: Pid::new(Pid::PAT).expect("PAT PID is valid"),
                transport_scrambling_control: TransportScramblingControl::NotScrambled,
                continuity_counter: ContinuityCounter::new(),
            },
            adaptation_field: None,
            payload: Some(TsPayload::Pat(Pat {
                transport_stream_id: TRANSPORT_STREAM_ID,
                version_number: VersionNumber::new(),
                table: vec![ProgramAssociation {
                    program_num: PROGRAM_NUMBER,
                    program_map_pid: Pid::new(PMT_PID).expect("PMT PID is valid"),
                }],
            })),
        };
        write_packet(writer, &pat)?;

        let pmt = TsPacket {
            header: TsHeader {
                transport_error_indicator: false,
                transport_priority: false,
                pid: Pid::new(PMT_PID).expect("PMT PID is valid"),
                transport_scrambling_control: TransportScramblingControl::NotScrambled,
                continuity_counter: ContinuityCounter::new(),
            },
            adaptation_field: None,
            payload: Some(TsPayload::Pmt(Pmt {
                program_num: PROGRAM_NUMBER,
                pcr_pid: Some(Pid::new(VIDEO_PID).expect("video PID is valid")),
                version_number: VersionNumber::new(),
                program_info: Vec::new(),
                es_info: vec![EsInfo {
                    stream_type: StreamType::H264,
                    elementary_pid: Pid::new(VIDEO_PID).expect("video PID is valid"),
                    descriptors: Vec::new(),
                }],
            })),
        };
        write_packet(writer, &pmt)
    }

    pub(crate) fn write_access_unit<W: Write>(
        &mut self,
        writer: &mut W,
        pts_us: u64,
        codec_config: bool,
        keyframe: bool,
        packet: &[u8],
    ) -> Result<(), String> {
        if packet.is_empty() {
            return Ok(());
        }
        let data = if has_annex_b_start_code(packet) {
            packet.to_vec()
        } else {
            let mut data = Vec::with_capacity(packet.len() + 4);
            data.extend_from_slice(&[0, 0, 0, 1]);
            data.extend_from_slice(packet);
            data
        };
        let pts = if codec_config {
            None
        } else {
            Some(self.normalized_timestamp(pts_us))
        };
        let pcr = pts.map(ClockReference::from);
        let pes_header_bytes = if pts.is_some() {
            PES_HEADER_WITH_PTS_BYTES
        } else {
            PES_HEADER_WITHOUT_PTS_BYTES
        };
        let adaptation_bytes = if pcr.is_some() {
            PCR_ADAPTATION_FIELD_BYTES
        } else {
            0
        };
        let first_payload_bytes = TS_PAYLOAD_BYTES - pes_header_bytes - adaptation_bytes;
        let first_len = first_payload_bytes.min(data.len());
        let first_bytes =
            Bytes::new(&data[..first_len]).expect("first PES payload fits one TS packet");
        let start = TsPacket {
            header: self.video_header(),
            adaptation_field: pcr.map(|clock| AdaptationField {
                discontinuity_indicator: false,
                random_access_indicator: keyframe,
                es_priority_indicator: false,
                pcr: Some(clock),
                opcr: None,
                splice_countdown: None,
                transport_private_data: Vec::new(),
                extension: None,
            }),
            payload: Some(TsPayload::PesStart(Pes {
                header: PesHeader {
                    stream_id: StreamId::new_video(VIDEO_STREAM_ID)
                        .expect("video stream id is valid"),
                    priority: false,
                    data_alignment_indicator: true,
                    copyright: false,
                    original_or_copy: false,
                    pts,
                    dts: None,
                    escr: None,
                },
                pes_packet_len: 0,
                data: first_bytes,
            })),
        };
        write_packet(writer, &start)?;

        for chunk in data[first_len..].chunks(Bytes::MAX_SIZE) {
            let packet = TsPacket {
                header: self.video_header(),
                adaptation_field: None,
                payload: Some(TsPayload::PesContinuation(
                    Bytes::new(chunk).expect("continuation chunk fits one TS packet"),
                )),
            };
            write_packet(writer, &packet)?;
        }
        Ok(())
    }

    fn video_header(&mut self) -> TsHeader {
        let continuity_counter = self.video_continuity;
        self.video_continuity.increment();
        TsHeader {
            transport_error_indicator: false,
            transport_priority: false,
            pid: Pid::new(VIDEO_PID).expect("video PID is valid"),
            transport_scrambling_control: TransportScramblingControl::NotScrambled,
            continuity_counter,
        }
    }

    fn normalized_timestamp(&mut self, pts_us: u64) -> Timestamp {
        let base = *self.base_pts_us.get_or_insert(pts_us);
        let ticks = ((pts_us.saturating_sub(base) as u128) * 9 / 100) as u64;
        Timestamp::new(ticks & Timestamp::MAX).expect("masked timestamp is valid")
    }
}

fn write_packet<W: Write>(writer: &mut W, packet: &TsPacket) -> Result<(), String> {
    TsPacketWriter::new(writer)
        .write_ts_packet(packet)
        .map_err(|error| format!("mpeg-ts packet write failed: {error}"))
}

fn has_annex_b_start_code(packet: &[u8]) -> bool {
    packet.starts_with(&[0, 0, 0, 1]) || packet.starts_with(&[0, 0, 1])
}

#[cfg(test)]
mod tests {
    use super::*;
    use mpeg2ts::pes::{PesPacketReader, ReadPesPacket};
    use mpeg2ts::ts::TsPacketReader;

    #[test]
    fn muxer_emits_parseable_h264_pes_access_units() {
        let mut muxer = MpegTsMuxer::new();
        let mut bytes = Vec::new();
        muxer.write_program_tables(&mut bytes).unwrap();
        muxer
            .write_access_unit(&mut bytes, 0, true, false, &[0, 0, 0, 1, 0x67, 0xAA])
            .unwrap();
        muxer
            .write_access_unit(&mut bytes, 1_000_000, false, true, &[0x65; 400])
            .unwrap();
        muxer
            .write_access_unit(&mut bytes, 1_100_000, false, false, &[0x41; 12])
            .unwrap();

        assert_eq!(bytes.len() % TsPacket::SIZE, 0);
        assert!(bytes.chunks(TsPacket::SIZE).all(|packet| packet[0] == 0x47));

        let mut reader = PesPacketReader::new(TsPacketReader::new(&bytes[..]));
        let config = reader.read_pes_packet().unwrap().unwrap();
        assert_eq!(config.data, [0, 0, 0, 1, 0x67, 0xAA]);
        assert_eq!(config.header.pts, None);

        let keyframe = reader.read_pes_packet().unwrap().unwrap();
        assert_eq!(keyframe.header.pts.unwrap().as_u64(), 0);
        assert_eq!(&keyframe.data[..5], &[0, 0, 0, 1, 0x65]);
        assert_eq!(keyframe.data.len(), 404);

        let next = reader.read_pes_packet().unwrap().unwrap();
        assert_eq!(next.header.pts.unwrap().as_u64(), 9_000);
        assert_eq!(
            next.data,
            [
                0, 0, 0, 1, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41
            ]
        );
        assert!(reader.read_pes_packet().unwrap().is_none());
    }

    #[test]
    fn annex_b_detection_accepts_three_and_four_byte_start_codes() {
        assert!(has_annex_b_start_code(&[0, 0, 0, 1, 0x67]));
        assert!(has_annex_b_start_code(&[0, 0, 1, 0x68]));
        assert!(!has_annex_b_start_code(&[0x67, 1, 2, 3]));
    }
}
