// Reads the list of files in a ZIP without unpacking or uploading it.

const CP437 = 'ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■\u00a0';

const END = 0x06054b50;
const END64_LOCATOR = 0x07064b50;
const END64 = 0x06064b50;
const ENTRY = 0x02014b50;

async function view(file, start, end) {
  return new DataView(await file.slice(start, end).arrayBuffer());
}

async function findDirectory(file) {
  // The end record is followed by a comment of at most 64 KB.
  const tailStart = Math.max(0, file.size - 22 - 65535);
  const tail = await view(file, tailStart, file.size);
  let position = tail.byteLength - 22;
  while (position >= 0 && tail.getUint32(position, true) !== END) {
    position--;
  }
  if (position < 0) {
    throw new Error('This is not a ZIP file');
  }
  const directory = {
    count: tail.getUint16(position + 10, true),
    size: tail.getUint32(position + 12, true),
    offset: tail.getUint32(position + 16, true),
  };
  const locator = position - 20;
  if (locator >= 0 && tail.getUint32(locator, true) === END64_LOCATOR) {
    const start = Number(tail.getBigUint64(locator + 8, true));
    const end64 = await view(file, start, start + 56);
    if (end64.byteLength < 56 || end64.getUint32(0, true) !== END64) {
      throw new Error('The ZIP file is damaged');
    }
    directory.count = Number(end64.getBigUint64(32, true));
    directory.size = Number(end64.getBigUint64(40, true));
    directory.offset = Number(end64.getBigUint64(48, true));
  }
  return directory;
}

function decodeAll(names) {
  const strict = new TextDecoder('utf-8', { fatal: true });
  try {
    return names.map(({ bytes }) => strict.decode(bytes));
  } catch {
    // Not UTF-8, so names without the UTF-8 flag use the DOS code page (as in ZipSource.java).
    const lenient = new TextDecoder();
    return names.map(({ bytes, utf8 }) => utf8 ? lenient.decode(bytes)
      : Array.from(bytes, b => b < 128 ? String.fromCharCode(b) : CP437[b - 128]).join(''));
  }
}

function sizeOf(directory, position, extraStart, extraLength) {
  const size = directory.getUint32(position + 24, true);
  if (size !== 0xffffffff) {
    return size;
  }
  for (let p = extraStart; p + 4 <= extraStart + extraLength;) {
    if (directory.getUint16(p, true) === 1) {
      return Number(directory.getBigUint64(p + 4, true));
    }
    p += 4 + directory.getUint16(p + 2, true);
  }
  return size;
}

/** Returns [{path, size}], the paths of directories end with a slash. */
export async function readZip(file) {
  const { count, size, offset } = await findDirectory(file);
  const directory = await view(file, offset, offset + size);
  const names = [];
  const sizes = [];
  let position = 0;
  for (let i = 0; i < count; i++) {
    if (position + 46 > directory.byteLength || directory.getUint32(position, true) !== ENTRY) {
      throw new Error('The ZIP file is damaged');
    }
    const nameLength = directory.getUint16(position + 28, true);
    const extraLength = directory.getUint16(position + 30, true);
    const commentLength = directory.getUint16(position + 32, true);
    const nameStart = position + 46;
    names.push({
      bytes: new Uint8Array(directory.buffer, nameStart, nameLength),
      utf8: (directory.getUint16(position + 8, true) & 0x800) !== 0,
    });
    sizes.push(sizeOf(directory, position, nameStart + nameLength, extraLength));
    position = nameStart + nameLength + extraLength + commentLength;
  }
  return decodeAll(names).map((path, i) => ({ path, size: sizes[i] }));
}
