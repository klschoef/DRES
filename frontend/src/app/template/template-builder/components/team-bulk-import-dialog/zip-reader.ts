/**
 * A minimal reader for ZIP files in the browser, without additional libraries.
 *
 * Supports stored and deflated entries (which is what the common tools produce). Encrypted entries and ZIP files
 * in ZIP64 format (larger than 4 GB or with more than 65535 entries) are not supported.
 */

/** A file in a ZIP file. */
export interface ZipEntry {
  /** Path of the file in the ZIP file, with '/' as separator. */
  name: string;
  /** The (uncompressed) content of the file. */
  data: ArrayBuffer;
}

/**
 * Reads the files of a ZIP file.
 *
 * @param buffer The content of the ZIP file.
 * @param accept Decides by the path of a file, whether it is read. Folders are never passed.
 * @return The accepted files, in the order of the ZIP file.
 * @throws Error If the content is not a ZIP file or uses a feature that is not supported.
 */
export async function readZip(buffer: ArrayBuffer, accept: (name: string) => boolean): Promise<ZipEntry[]> {
  const view = new DataView(buffer);
  const size = buffer.byteLength;

  /* End of central directory record: 22 bytes, followed by a comment of at most 65535 bytes. */
  let end = -1;
  for (let i = size - 22; i >= 0 && i >= size - 22 - 65535; i--) {
    if (view.getUint32(i, true) === 0x06054b50) {
      end = i;
      break;
    }
  }
  if (end < 0) {
    throw new Error('The file is not a ZIP file.');
  }
  const count = view.getUint16(end + 10, true);
  let offset = view.getUint32(end + 16, true);
  if (count === 0xffff || offset === 0xffffffff) {
    throw new Error('ZIP files in ZIP64 format are not supported.');
  }

  const decoder = new TextDecoder('utf-8');
  const entries: ZipEntry[] = [];
  for (let n = 0; n < count; n++) {
    /* Central directory file header. */
    if (offset + 46 > size || view.getUint32(offset, true) !== 0x02014b50) {
      throw new Error('The ZIP file is damaged.');
    }
    const flags = view.getUint16(offset + 8, true);
    const method = view.getUint16(offset + 10, true);
    const compressedSize = view.getUint32(offset + 20, true);
    const nameLength = view.getUint16(offset + 28, true);
    const extraLength = view.getUint16(offset + 30, true);
    const commentLength = view.getUint16(offset + 32, true);
    const localOffset = view.getUint32(offset + 42, true);
    const name = decoder.decode(new Uint8Array(buffer, offset + 46, nameLength)).replace(/\\/g, '/');
    offset += 46 + nameLength + extraLength + commentLength;

    if (name.endsWith('/') || !accept(name)) {
      continue;
    }
    if ((flags & 0x1) !== 0) {
      throw new Error(`'${name}' is encrypted. Encrypted ZIP files are not supported.`);
    }
    if (compressedSize === 0xffffffff || localOffset === 0xffffffff) {
      throw new Error('ZIP files in ZIP64 format are not supported.');
    }

    /* Local file header, followed by the content of the file. */
    if (localOffset + 30 > size || view.getUint32(localOffset, true) !== 0x04034b50) {
      throw new Error('The ZIP file is damaged.');
    }
    const start = localOffset + 30 + view.getUint16(localOffset + 26, true) + view.getUint16(localOffset + 28, true);
    if (start + compressedSize > size) {
      throw new Error('The ZIP file is damaged.');
    }
    const content = buffer.slice(start, start + compressedSize);
    if (method === 0) {
      entries.push({ name: name, data: content });
    } else if (method === 8) {
      entries.push({ name: name, data: await inflate(content) });
    } else {
      throw new Error(`'${name}' is compressed with a method that is not supported.`);
    }
  }
  return entries;
}

/** Decompresses deflated data. */
async function inflate(data: ArrayBuffer): Promise<ArrayBuffer> {
  if (typeof DecompressionStream === 'undefined') {
    throw new Error('This browser cannot read compressed ZIP files. Please use a current browser.');
  }
  const stream = new Blob([data]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
  return new Response(stream).arrayBuffer();
}
