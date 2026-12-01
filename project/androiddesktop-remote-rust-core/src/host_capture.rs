use cpu_time::ThreadTime;
use std::sync::mpsc;
use std::time::{Duration, Instant};

#[derive(Clone, Copy, PartialEq)]
pub(super) struct Rate {
    pub fps: u32,
    pub cpu_percent: u32,
}

impl Rate {
    pub fn parse(value: &str) -> Result<Self, String> {
        let (fps, cpu) = value.split_once('|').unwrap_or((value, "100"));
        let fps = fps.parse::<u32>().map_err(|_| "invalid frame rate")?;
        let cpu_percent = cpu
            .parse::<u32>()
            .map_err(|_| "invalid worker CPU percent")?;
        if fps > 60 || cpu_percent > 100 || (fps > 0 && cpu_percent == 0) {
            return Err("invalid host capture budget".into());
        }
        Ok(Self { fps, cpu_percent })
    }

    fn next_start(self, start: Instant, cpu: Duration) -> Instant {
        let period = Duration::from_secs_f64(1.0 / self.fps as f64);
        start + period.max(cpu * 100 / self.cpu_percent)
    }
}

pub(super) struct Frame {
    pub pixels: (u32, u32),
    pub logical: (u32, u32),
    pub jpeg: Vec<u8>,
    start: Instant,
    cpu: Duration,
}

fn capture(window_id: u64) -> Result<Frame, String> {
    let start = Instant::now();
    let cpu = ThreadTime::try_now().map_err(|e| format!("capture CPU clock: {e}"))?;
    let source = super::find_window(window_id)?;
    let logical = (
        source.width().map_err(|e| e.to_string())?,
        source.height().map_err(|e| e.to_string())?,
    );
    let image = source.capture_image().map_err(|e| e.to_string())?;
    let pixels = image.dimensions();
    let rgb = image::DynamicImage::ImageRgba8(image).to_rgb8();
    let mut jpeg = Vec::new();
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut jpeg, 80)
        .encode_image(&rgb)
        .map_err(|e| e.to_string())?;
    if jpeg.len() > 16 * 1024 * 1024 {
        return Err("host window frame exceeds 16 MiB".into());
    }
    let cpu = cpu
        .try_elapsed()
        .map_err(|e| format!("capture CPU clock: {e}"))?;
    Ok(Frame {
        pixels,
        logical,
        jpeg,
        start,
        cpu,
    })
}

/// Only the capture worker spends the frame budget. The TLS loop continues to poll input.
pub(super) struct Capture {
    request: mpsc::Sender<()>,
    frames: mpsc::Receiver<Result<Frame, String>>,
    pending: bool,
    discard_pending: bool,
    next: Instant,
    rate: Rate,
}

impl Capture {
    pub fn new(window_id: u64) -> Result<Self, String> {
        let (request, requests) = mpsc::channel();
        let (results, frames) = mpsc::channel();
        std::thread::Builder::new()
            .name(format!("window-capture-{window_id}"))
            .spawn(move || {
                while requests.recv().is_ok() {
                    if results.send(capture(window_id)).is_err() {
                        break;
                    }
                }
            })
            .map_err(|e| e.to_string())?;
        Ok(Self {
            request,
            frames,
            pending: false,
            discard_pending: false,
            next: Instant::now(),
            rate: Rate {
                fps: 30,
                cpu_percent: 100,
            },
        })
    }

    pub fn set_rate(&mut self, rate: Rate) {
        if self.rate == rate {
            return;
        }
        if self.pending && rate.fps == 0 {
            self.discard_pending = true;
        }
        self.rate = rate;
        self.next = Instant::now();
    }

    pub fn poll(&mut self) -> Result<Option<Frame>, String> {
        let mut ready = None;
        match self.frames.try_recv() {
            Ok(result) => {
                self.pending = false;
                if !self.discard_pending && self.rate.fps != 0 {
                    let frame = result?;
                    self.next = self.rate.next_start(frame.start, frame.cpu);
                    ready = Some(frame);
                }
                self.discard_pending = false;
            }
            Err(mpsc::TryRecvError::Empty) => {}
            Err(mpsc::TryRecvError::Disconnected) => {
                return Err("host capture worker closed".into());
            }
        }
        if self.rate.fps > 0 && !self.pending && Instant::now() >= self.next {
            self.request
                .send(())
                .map_err(|_| "host capture worker closed")?;
            self.pending = true;
        }
        Ok(ready)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn negotiated_cpu_and_legacy_frame_rates_schedule_the_next_capture() {
        let start = Instant::now();
        let work = Duration::from_millis(25);
        assert_eq!(
            Rate::parse("30|10").unwrap().next_start(start, work) - start,
            Duration::from_millis(250)
        );
        assert_eq!(
            Rate::parse("20").unwrap().next_start(start, work) - start,
            Duration::from_millis(50)
        );
        assert_eq!(Rate::parse("0|0").unwrap().fps, 0);
        assert!(Rate::parse("20|0").is_err());
    }
}
