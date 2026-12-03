"""Scan the compiled layout XMLs of an APK for literal dimension values.

Binary AXML keeps attribute names in the string pool and dimension values as typed
data, so a `layout_marginTop="44dp"` literal can be found without decompiling:
walk every res/layout*/**.xml entry, read the start tags and report the attributes
whose name looks like a spacing attribute and whose value is a dimension.

Usage:
    python axml_scan.py <apk> [values...]
Example:
    python axml_scan.py anjuke.apk 31 40 44
"""
import os
import struct
import sys
import zipfile

TYPE_DIMENSION = 0x05
TYPE_INT_DEC = 0x10
TYPE_INT_HEX = 0x11
UNIT_NAMES = {0: "px", 1: "dp", 2: "sp", 3: "pt", 4: "in", 5: "mm"}

SPACING_HINTS = ("margin", "padding", "height", "inset", "offset")


def read_string_pool(data, off):
    """Returns (strings, strings_start, offsets) for the string pool at off."""
    chunk_type, header_size, size = struct.unpack_from("<HHI", data, off)
    string_count, style_count, flags, strings_start, styles_start = struct.unpack_from(
        "<IIIII", data, off + 8)
    utf8 = (flags & (1 << 8)) != 0
    offsets = struct.unpack_from("<%dI" % string_count, data, off + header_size)
    base = off + strings_start
    strings = []
    for i in range(string_count):
        p = base + offsets[i]
        if utf8:
            # utf16 length (1 or 2 bytes), then utf8 length (1 or 2 bytes)
            n = data[p]
            p += 2 if (n & 0x80) else 1
            n = data[p]
            if n & 0x80:
                n = ((n & 0x7F) << 8) | data[p + 1]
                p += 2
            else:
                p += 1
            strings.append(data[p:p + n].decode("utf-8", "replace"))
        else:
            n = struct.unpack_from("<H", data, p)[0]
            p += 2
            if n & 0x8000:
                n = ((n & 0x7FFF) << 16) | struct.unpack_from("<H", data, p)[0]
                p += 2
            strings.append(data[p:p + n * 2].decode("utf-16-le", "replace"))
    return strings


def dimension_value(data, type_, value):
    """Returns a printable value for a typed attribute value, or None."""
    if type_ == TYPE_DIMENSION:
        mantissa = value >> 8
        radix = (value >> 4) & 0x3
        unit = value & 0xF
        # Only the common radix 0 (float mantissa) is decoded; that is what aapt emits.
        if radix == 0:
            return "%d%s" % (mantissa, UNIT_NAMES.get(unit, "?"))
        return None
    if type_ in (TYPE_INT_DEC, TYPE_INT_HEX):
        return "%dpx" % value
    return None


def scan_xml(data, wanted):
    """Yields (attribute name, value) for the spacing attributes that match wanted."""
    if len(data) < 8:
        return
    chunk_type, header_size, total = struct.unpack_from("<HHI", data, 0)
    if chunk_type != 0x0003:
        return
    strings = None
    off = header_size
    while off + 8 <= min(total, len(data)):
        ctype, cheader, csize = struct.unpack_from("<HHI", data, off)
        if csize == 0:
            break
        if ctype == 0x0001:  # string pool
            strings = read_string_pool(data, off)
        elif ctype == 0x0102 and strings:  # start tag
            name_idx = struct.unpack_from("<I", data, off + 20)[0]
            attr_start, attr_size, attr_count = struct.unpack_from("<HHH", data, off + 24)
            for i in range(attr_count):
                a = off + 16 + attr_start + i * attr_size
                if a + 20 > len(data):
                    break
                a_name_idx = struct.unpack_from("<I", data, a + 4)[0]
                v_size, v_res0, v_type, v_data = struct.unpack_from("<HBBI", data, a + 12)
                if a_name_idx >= len(strings):
                    continue
                attr_name = strings[a_name_idx]
                printable = dimension_value(data, v_type, v_data)
                if printable is None:
                    continue
                if wanted and printable not in wanted:
                    continue
                if attr_name and not any(h in attr_name.lower() for h in SPACING_HINTS):
                    continue
                tag = strings[name_idx] if name_idx < len(strings) else "?"
                yield tag, attr_name, printable
        off += csize


def main():
    apk = sys.argv[1]
    wanted = set(sys.argv[2:]) if len(sys.argv) > 2 else set()
    found = 0
    with zipfile.ZipFile(apk) as z:
        names = [n for n in z.namelist()
                 if n.startswith("res/") and n.endswith(".xml") and "/layout" in n]
        for name in names:
            try:
                data = z.read(name)
            except KeyError:
                continue
            hits = list(scan_xml(data, wanted))
            if hits:
                for tag, attr, value in hits:
                    print("%s: <%s> %s=%s" % (name, tag, attr, value))
                    found += 1
    print("--- %d hits in %d layout files (%s)" % (found, len(names), apk))


if __name__ == "__main__":
    main()
