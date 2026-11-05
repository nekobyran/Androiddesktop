'use strict';
// Rendering projection for native workbook dimensions. Rust owns the document.
// Sparse viewport traversal follows x-spreadsheet (MIT); no upstream code is copied.
(() => {
  const clamp = (value, low, high) => Math.max(low, Math.min(high, value));
  class SheetAxis {
    constructor(count, defaultSize, spans, project) {
      this.count = count;
      this.runs = [];
      this.total = 0;
      let next = 1;
      const append = (start, end, size) => {
        if (end < start) return;
        size = size === 0 ? 0 : Math.max(1, Math.round(size));
        const previous = this.runs[this.runs.length - 1];
        if (previous && previous.end + 1 === start && previous.size === size) {
          previous.end = end;
          this.total += (end - start + 1) * size;
          previous.limit = this.total;
        } else {
          const offset = this.total;
          this.total += (end - start + 1) * size;
          this.runs.push({start, end, size, offset, limit:this.total});
        }
      };
      for (const span of spans) {
        append(next, span.start - 1, defaultSize);
        append(span.start, span.end, project(span));
        next = span.end + 1;
      }
      append(next, count, defaultSize);
    }
    runIndex(index) {
      let low = 0, high = this.runs.length - 1;
      while (low < high) {
        const mid = (low + high) >>> 1;
        if (this.runs[mid].end < index) low = mid + 1;
        else high = mid;
      }
      return low;
    }
    run(index) { return this.runs[this.runIndex(index)]; }
    offset(index) {
      if (index > this.count) return this.total;
      index = Math.max(1, index);
      const run = this.run(index);
      return run.offset + (index - run.start) * run.size;
    }
    size(index) { return index >= 1 && index <= this.count ? this.run(index).size : 0; }
    locate(pixel) {
      if (this.total === 0) return null;
      pixel = clamp(pixel, 0, Math.max(0, this.total - 0.000001));
      let low = 0, high = this.runs.length - 1;
      while (low < high) {
        const mid = (low + high) >>> 1;
        if (this.runs[mid].limit <= pixel) low = mid + 1;
        else high = mid;
      }
      const run = this.runs[low];
      return Math.min(run.end, run.start + Math.floor((pixel - run.offset) / run.size));
    }
    nearest(index, direction = 1) {
      if (this.total === 0) return null;
      index = clamp(index, 1, this.count);
      const position = this.runIndex(index), run = this.runs[position];
      if (run.size) return index;
      for (let i = position + direction; i >= 0 && i < this.runs.length; i += direction) {
        if (this.runs[i].size) return direction > 0 ? this.runs[i].start : this.runs[i].end;
      }
      return null;
    }
    next(index, direction) {
      const target = index + direction;
      return target < 1 || target > this.count ? null : this.nearest(target, direction);
    }
    visible(pixel, extent, overscan = 0) {
      const first = this.locate(pixel), last = this.locate(pixel + Math.max(0, extent - 0.000001));
      if (first === null || last === null) return [];
      let start = first, end = last;
      for (let i = 0; i < overscan; i++) {
        start = this.next(start, -1) ?? start;
        end = this.next(end, 1) ?? end;
      }
      const result = [];
      for (let index = start; index !== null && index <= end; index = this.next(index, 1)) {
        result.push({index, offset:this.offset(index), size:this.size(index)});
      }
      return result;
    }
    anchor(pixel) {
      const index = this.locate(pixel);
      return index === null ? null : {index, fraction:(pixel - this.offset(index)) / this.size(index)};
    }
    restore(anchor) {
      if (!anchor) return 0;
      const index = this.nearest(anchor.index, 1) ?? this.nearest(anchor.index, -1);
      return index === null ? 0 : this.offset(index) + clamp(anchor.fraction, 0, 1) * this.size(index);
    }
  }
  function ranges(entries) {
    const result = [];
    for (const {index} of entries) {
      const last = result[result.length - 1];
      if (last && last.end + 1 === index) last.end = index;
      else result.push({start:index, end:index});
    }
    return result;
  }
  function viewportBatches(rows, columns) {
    const columnCount = columns.reduce((count, range) => count + range.end - range.start + 1, 0);
    const batchSize = Math.floor(1000000 / columnCount), batches = [];
    let batch = [], remaining = batchSize;
    for (const range of rows) {
      let start = range.start;
      while (start <= range.end) {
        const end = Math.min(range.end, start + remaining - 1);
        batch.push({start, end});
        remaining -= end - start + 1;
        start = end + 1;
        if (remaining === 0) { batches.push(batch); batch = []; remaining = batchSize; }
      }
    }
    if (batch.length) batches.push(batch);
    return batches;
  }
  const rowPixels = (points, zoom = 1) => Math.max(1, Math.round(points * 4 / 3 * zoom));
  // OOXML width already includes the cell margin. baseColWidth does not.
  function columnPixels(width, baseWidth, maxDigitWidth, zoom = 1) {
    const pixels = width === null || width === undefined
      ? Math.floor(baseWidth * maxDigitWidth + 5)
      : Math.floor((256 * width + Math.floor(128 / maxDigitWidth)) / 256 * maxDigitWidth);
    return Math.max(1, Math.round(pixels * zoom));
  }
  function columnWidthForPixels(pixels, maxDigitWidth, zoom = 1) {
    const target = pixels / zoom;
    return clamp(Math.ceil((target / maxDigitWidth - Math.floor(128 / maxDigitWidth) / 256) * 256) / 256, 1 / 256, 255);
  }
  globalThis.SelfOfficeGeometry = Object.freeze({SheetAxis, ranges, viewportBatches, rowPixels, columnPixels, columnWidthForPixels});
})();
