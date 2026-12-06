#!/usr/bin/env python3
"""
最小二维码编码器：字节模式，纠错等级 M，版本 1–10。

只为了把「通道行」变成一张能扫的图，所以刻意不带任何依赖，也不做多余的事：
固定字节模式、固定 M 级、版本按长度自动选，掩码按标准四条罚分挑一个。

用法：
    from qr import png
    png("ntfy.sh/rc123#abc", "qr.png")
"""

import zlib
import struct

# 版本 → (数据码字数, 每块纠错码字数, 块数)，纠错等级 M
# 这几个版本在 M 级下都是单块，省掉分组表
SPEC_M = {
    1: (16, 10, 1),
    2: (28, 16, 1),
    3: (44, 26, 1),
    4: (64, 18, 2),
    5: (86, 24, 2),
    6: (108, 16, 4),
    7: (124, 18, 4),
    8: (154, 22, 4),
    9: (182, 22, 5),
    10: (216, 26, 5),
}

# 版本 → 对齐图形中心坐标
ALIGN = {
    1: [], 2: [6, 18], 3: [6, 22], 4: [6, 26], 5: [6, 30],
    6: [6, 34], 7: [6, 22, 38], 8: [6, 24, 42], 9: [6, 26, 46], 10: [6, 28, 50],
}


def _rs_ecc(data, ecc_len):
    """Reed-Solomon 纠错码字，GF(256)，本原多项式 0x11D。"""
    exp = [0] * 512
    log = [0] * 256
    x = 1
    for i in range(255):
        exp[i] = x
        log[x] = i
        x <<= 1
        if x & 0x100:
            x ^= 0x11D
    for i in range(255, 512):
        exp[i] = exp[i - 255]

    def mul(a, b):
        if a == 0 or b == 0:
            return 0
        return exp[log[a] + log[b]]

    # 生成多项式 (x - a^0)(x - a^1)...
    gen = [1]
    for i in range(ecc_len):
        gen = [mul(g, 1) for g in gen] + [0]
        for j in range(len(gen) - 1, 0, -1):
            gen[j] ^= mul(gen[j - 1], exp[i])

    rem = list(data) + [0] * ecc_len
    for i in range(len(data)):
        coef = rem[i]
        if coef == 0:
            continue
        for j in range(1, len(gen)):
            rem[i + j] ^= mul(gen[j], coef)
    return rem[len(data):]


def _bits(data):
    out = []
    for byte in data:
        for i in range(7, -1, -1):
            out.append((byte >> i) & 1)
    return out


def _pad_bits(bits, total_bits):
    """补到容量：0xEC 0x11 交替，最后一组不足时补 0。"""
    bits = bits + [0] * min(4, total_bits - len(bits))
    bits += [0] * ((8 - len(bits) % 8) % 8)
    i = 0
    while len(bits) < total_bits:
        bits += _bits([0xEC if i % 2 == 0 else 0x11])
        i += 1
    return bits[:total_bits]


def _matrix(version, codewords):
    """按标准摆放：功能区先占位并记下来，数据只往剩下的格子里填。

    功能区必须单独记录：掩码只作用于数据区，连功能区一起翻转会把三个定位角抹掉。
    """
    size = version * 4 + 17
    m = [[0] * size for _ in range(size)]
    func = [[False] * size for _ in range(size)]

    def finder(r, c):
        for dr in range(0, 7):
            for dc in range(0, 7):
                ring = dr in (0, 6) or dc in (0, 6)
                core = 2 <= dr <= 4 and 2 <= dc <= 4
                m[r + dr][c + dc] = 1 if (ring or core) else 0
        # 分隔带
        for i in range(8):
            for (rr, cc) in ((r + 7, c + i), (r + i, c + 7), (r + 7, c + 7)):
                if 0 <= rr < size and 0 <= cc < size:
                    m[rr][cc] = 0
        for dr in range(-1, 8):
            for dc in range(-1, 8):
                rr, cc = r + dr, c + dc
                if 0 <= rr < size and 0 <= cc < size:
                    func[rr][cc] = True

    finder(0, 0)
    finder(0, size - 7)
    finder(size - 7, 0)

    for i in range(8, size - 8):
        m[6][i] = 1 - (i % 2)
        m[i][6] = 1 - (i % 2)
        func[6][i] = True
        func[i][6] = True

    centers = ALIGN[version]
    for r in centers:
        for c in centers:
            if (r < 8 and c < 8) or (r < 8 and c > size - 9) or (r > size - 9 and c < 8):
                continue
            for dr in range(-2, 3):
                for dc in range(-2, 3):
                    edge = max(abs(dr), abs(dc))
                    m[r + dr][c + dc] = 0 if edge == 1 else 1
                    func[r + dr][c + dc] = True

    def reserve(r, c):
        if 0 <= r < size and 0 <= c < size:
            func[r][c] = True

    for i in range(9):
        reserve(8, i)
        reserve(i, 8)
    for i in range(8):
        reserve(8, size - 1 - i)
        reserve(size - 1 - i, 8)
    if version >= 7:
        for i in range(6):
            for j in range(3):
                reserve(size - 11 + j, i)
                reserve(i, size - 11 + j)

    bit_iter = iter(codewords)
    upward = True
    col = size - 1
    while col > 0:
        if col == 6:
            col -= 1
        rows = range(size - 1, -1, -1) if upward else range(size)
        for row in rows:
            for c in (col, col - 1):
                if not func[row][c]:
                    m[row][c] = next(bit_iter, 0)
        upward = not upward
        col -= 2
    return m, func


def _mask(m, func, size, pattern):
    out = [row[:] for row in m]
    for r in range(size):
        for c in range(size):
            if func[r][c]:
                continue
            if pattern == 0:
                on = (r + c) % 2 == 0
            elif pattern == 1:
                on = r % 2 == 0
            elif pattern == 2:
                on = c % 3 == 0
            elif pattern == 3:
                on = (r + c) % 3 == 0
            elif pattern == 4:
                on = (r // 2 + c // 3) % 2 == 0
            elif pattern == 5:
                on = (r * c) % 2 + (r * c) % 3 == 0
            elif pattern == 6:
                on = ((r * c) % 2 + (r * c) % 3) % 2 == 0
            else:
                on = ((r + c) % 2 + (r * c) % 3) % 2 == 0
            if on:
                out[r][c] ^= 1
    return out


def _format_bits(mask):
    # 纠错等级 M 的两位是 00
    data = (0b00 << 3) | mask
    rem = data << 10
    for i in range(4, -1, -1):
        if rem & (1 << (10 + i)):
            rem ^= 0b10100110111 << i
    return ((data << 10) | rem) ^ 0b101010000010010


def _version_bits(version):
    rem = version << 12
    for i in range(5, -1, -1):
        if rem & (1 << (12 + i)):
            rem ^= 0b1111100100101 << i
    return (version << 12) | rem


def _place_format(m, size, mask):
    bits = _format_bits(mask)
    seq = [(bits >> (14 - i)) & 1 for i in range(15)]

    for i in range(6):
        m[8][i] = seq[i]
    m[8][7] = seq[6]
    m[8][8] = seq[7]
    m[7][8] = seq[8]
    for i in range(9, 15):
        m[14 - i][8] = seq[i]

    for i in range(8):
        m[size - 1 - i][8] = seq[i]
    for i in range(8, 15):
        m[8][size - 15 + i] = seq[i]

    # 固定黑点
    m[size - 8][8] = 1


def _place_version(m, size, version):
    if version < 7:
        return
    bits = _version_bits(version)
    for i in range(18):
        bit = (bits >> i) & 1
        r, c = i // 3, i % 3
        m[size - 11 + c][r] = bit
        m[r][size - 11 + c] = bit


def _penalty(m, size):
    score = 0
    for grid in (m, [list(x) for x in zip(*m)]):
        for row in grid:
            run, prev = 1, row[0]
            for v in row[1:]:
                if v == prev:
                    run += 1
                else:
                    if run >= 5:
                        score += 3 + (run - 5)
                    run, prev = 1, v
            if run >= 5:
                score += 3 + (run - 5)
    for r in range(size):
        for c in range(size):
            if r + 1 < size and c + 1 < size:
                block = (m[r][c], m[r][c + 1], m[r + 1][c], m[r + 1][c + 1])
                if len(set(block)) == 1:
                    score += 3
    dark = sum(sum(1 for v in row if v == 1) for row in m)
    ratio = dark * 100 // (size * size)
    score += abs(ratio - 50) // 5 * 10
    return score


def encode(text, ecc="M"):
    if ecc != "M":
        raise ValueError("只实现了 M 级纠错")
    data = text.encode("utf-8")
    version = None
    for v, (capacity, _, _) in SPEC_M.items():
        # 4 位模式指示 + 字符计数（版本 1–9 是 8 位，10 是 16 位）+ 数据
        count_bits = 8 if v <= 9 else 16
        if 4 + count_bits + 8 * len(data) <= capacity * 8:
            version = v
            break
    if version is None:
        raise ValueError("内容太长，最多 %d 字节" % SPEC_M[10][0])

    capacity, ecc_len, blocks = SPEC_M[version]
    total_bits = capacity * 8
    # 模式指示器是 4 位，不是 1 个字节：按字节写会整体错开半个码字
    bits = [0, 1, 0, 0] + _bits([len(data)])[-(8 if version <= 9 else 16):]
    bits += _bits(data)
    bits = _pad_bits(bits, total_bits)

    raw = [sum(bits[i + j] << (7 - j) for j in range(8)) for i in range(0, total_bits, 8)]
    per_block = capacity // blocks
    data_blocks, ecc_blocks = [], []
    for b in range(blocks):
        chunk = raw[b * per_block:(b + 1) * per_block]
        data_blocks.append(chunk)
        ecc_blocks.append(_rs_ecc(chunk, ecc_len))

    interleaved = []
    for i in range(per_block):
        for b in range(blocks):
            interleaved.append(data_blocks[b][i])
    for i in range(ecc_len):
        for b in range(blocks):
            interleaved.append(ecc_blocks[b][i])

    codeword_bits = _bits(interleaved)
    size = version * 4 + 17
    base, func = _matrix(version, codeword_bits)

    best, best_score = None, None
    for mask in range(8):
        cand = _mask(base, func, size, mask)
        _place_format(cand, size, mask)
        _place_version(cand, size, version)
        score = _penalty(cand, size)
        if best_score is None or score < best_score:
            best, best_score, chosen = cand, score, mask
    return [[1 if v == 1 else 0 for v in row] for row in best], chosen


def png(text, path, scale=8, border=4):
    """写一张黑白 PNG，scale 是每个模块的像素数。"""
    matrix, _ = encode(text)
    size = len(matrix)
    side = (size + border * 2) * scale
    rows = []
    for y in range(side):
        my = y // scale - border
        row = bytearray([0])
        for x in range(side):
            mx = x // scale - border
            dark = 0 <= my < size and 0 <= mx < size and matrix[my][mx] == 1
            row.extend((0, 0, 0) if dark else (255, 255, 255))
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(kind, payload):
        body = kind + payload
        return struct.pack(">I", len(payload)) + body + struct.pack(">I", zlib.crc32(body) & 0xFFFFFFFF)

    data = (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", side, side, 8, 2, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(raw, 9))
        + chunk(b"IEND", b"")
    )
    with open(path, "wb") as f:
        f.write(data)
    return path


if __name__ == "__main__":
    import sys
    if len(sys.argv) < 3:
        raise SystemExit("用法: qr.py <文本> <输出.png>")
    print(png(sys.argv[1], sys.argv[2]))
