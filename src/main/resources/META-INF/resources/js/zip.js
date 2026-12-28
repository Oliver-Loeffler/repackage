// Reads the list of files in a ZIP without unpacking or uploading it.

const CP437 = 'ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■\u00a0';

const END = 0x06054b50;
const END64_LOCATOR = 0x07064b50;
const END64 = 0x06064b50;
const ENTRY = 0x02014b50;
const LOCAL_ENTRY = 0x04034b50;
const LARGE = 0xffffffff;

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

/** The sizes and the position of an entry. For large files, those that do not fit are in the extra field in this order. */
function location(directory, position, extraStart, extraLength) {
  const values = [24, 20, 42].map(field => directory.getUint32(position + field, true));
  for (let p = extraStart; values.includes(LARGE) && p + 4 <= extraStart + extraLength;) {
    if (directory.getUint16(p, true) === 1) {
      let next = p + 4;
      return values.map(value => {
        if (value !== LARGE) {
          return value;
        }
        next += 8;
        return Number(directory.getBigUint64(next - 8, true));
      });
    }
    p += 4 + directory.getUint16(p + 2, true);
  }
  return values;
}

async function readEntries(file) {
  const { count, size, offset } = await findDirectory(file);
  const directory = await view(file, offset, offset + size);
  const names = [];
  const entries = [];
  let position = 0;
  for (let i = 0; i < count; i++) {
    if (position + 46 > directory.byteLength || directory.getUint32(position, true) !== ENTRY) {
      throw new Error('The ZIP file is damaged');
    }
    const flags = directory.getUint16(position + 8, true);
    const nameLength = directory.getUint16(position + 28, true);
    const extraLength = directory.getUint16(position + 30, true);
    const commentLength = directory.getUint16(position + 32, true);
    const nameStart = position + 46;
    names.push({ bytes: new Uint8Array(directory.buffer, nameStart, nameLength), utf8: (flags & 0x800) !== 0 });
    const [unpacked, packed, start] = location(directory, position, nameStart + nameLength, extraLength);
    entries.push({
      size: unpacked, packed, start, encrypted: (flags & 1) !== 0, method: directory.getUint16(position + 10, true),
    });
    position = nameStart + nameLength + extraLength + commentLength;
  }
  return decodeAll(names).map((path, i) => ({ path, ...entries[i] }));
}

/** Returns [{path, size}], the paths of directories end with a slash. */
export async function readZip(file) {
  return (await readEntries(file)).map(({ path, size }) => ({ path, size }));
}

async function unpack(file, { path, size, packed, start, encrypted, method }) {
  const header = await view(file, start, start + 30);
  if (header.byteLength < 30 || header.getUint32(0, true) !== LOCAL_ENTRY) {
    throw new Error('The ZIP file is damaged');
  }
  if (encrypted || ![0, 8].includes(method)) {
    throw new Error(`"${path}" is ${encrypted ? 'encrypted' : 'compressed with an unknown method'}`);
  }
  const contentStart = start + 30 + header.getUint16(26, true) + header.getUint16(28, true);
  let content = file.slice(contentStart, contentStart + packed);
  if (method === 8) {
    try {
      content = await new Response(content.stream().pipeThrough(new DecompressionStream('deflate-raw'))).blob();
    } catch {
      throw new Error(`"${path}" is damaged`);
    }
  }
  if (content.size !== size) {
    throw new Error(`"${path}" is damaged`);
  }
  return new File([content], path.split(/[/\\]/).pop());
}

/** Unpacks the files in a ZIP whose path is accepted. Each one becomes a File with the name it has without its folder. */
export async function unpackZip(file, accept) {
  const files = [];
  for (const entry of await readEntries(file)) {
    if (accept(entry.path)) {
      files.push(await unpack(file, entry));
    }
  }
  return files;
}
