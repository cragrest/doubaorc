"""AES-256-CTR + HMAC-SHA256，供通道信封使用。

为什么自己写：手机端用 javax.crypto，命令行这边如果为了加密去装 pycryptodome，
"拿到一段提示词就能跑"的前提就没了。CTR 模式只需要实现 AES 分组加密本身，
密钥流是纯异或，代码量可控，也不用处理填充。
"""


def _xtime(a: int) -> int:
    a <<= 1
    return (a ^ 0x11B) if a & 0x100 else a


def _mul(a: int, b: int) -> int:
    out = 0
    while b:
        if b & 1:
            out ^= a
        a = _xtime(a) & 0xFF
        b >>= 1
    return out


def _build_sbox():
    # 用 3 作生成元建 exp/log 表，再取乘法逆元做仿射变换：短且不会有循环写错的风险
    exp = [0] * 256
    log = [0] * 256
    x = 1
    for i in range(255):
        exp[i] = x
        log[x] = i
        x = _mul(x, 3)
    sbox = [0] * 256
    for a in range(256):
        inv = 0 if a == 0 else exp[(255 - log[a]) % 255]
        v = inv
        for shift in range(1, 5):
            v ^= ((inv << shift) | (inv >> (8 - shift))) & 0xFF
        sbox[a] = v ^ 0x63
    inv_box = [0] * 256
    for i, v in enumerate(sbox):
        inv_box[v] = i
    return sbox, inv_box


SBOX, _INV = _build_sbox()


def _expand_key(key: bytes):
    nk = len(key) // 4
    nr = nk + 6
    w = [list(key[4 * i:4 * i + 4]) for i in range(nk)]
    rcon = 1
    for i in range(nk, 4 * (nr + 1)):
        temp = list(w[i - 1])
        if i % nk == 0:
            temp = temp[1:] + temp[:1]
            temp = [SBOX[b] for b in temp]
            temp[0] ^= rcon
            rcon = _xtime(rcon) & 0xFF
        elif nk > 6 and i % nk == 4:
            temp = [SBOX[b] for b in temp]
        w.append([w[i - nk][j] ^ temp[j] for j in range(4)])
    return [sum(w[4 * r:4 * r + 4], []) for r in range(nr + 1)], nr


def _encrypt_block(round_keys, nr, block: bytes) -> bytes:
    s = [b ^ k for b, k in zip(block, round_keys[0])]
    for rnd in range(1, nr + 1):
        # SubBytes + ShiftRows
        s = [SBOX[s[(i + 4 * (i % 4)) % 16]] for i in range(16)]
        if rnd != nr:
            mixed = [0] * 16
            for c in range(4):
                a0, a1, a2, a3 = s[4 * c:4 * c + 4]
                mixed[4 * c + 0] = _xtime(a0) ^ (_xtime(a1) ^ a1) ^ a2 ^ a3
                mixed[4 * c + 1] = a0 ^ _xtime(a1) ^ (_xtime(a2) ^ a2) ^ a3
                mixed[4 * c + 2] = a0 ^ a1 ^ _xtime(a2) ^ (_xtime(a3) ^ a3)
                mixed[4 * c + 3] = (_xtime(a0) ^ a0) ^ a1 ^ a2 ^ _xtime(a3)
            s = [v & 0xFF for v in mixed]
        s = [b ^ k for b, k in zip(s, round_keys[rnd])]
    return bytes(s)


def _keystream(key: bytes, iv: bytes, length: int) -> bytes:
    round_keys, nr = _expand_key(key)
    counter = int.from_bytes(iv, "big")
    out = bytearray()
    while len(out) < length:
        out += _encrypt_block(round_keys, nr, counter.to_bytes(16, "big"))
        counter = (counter + 1) % (1 << 128)
    return bytes(out[:length])


def ctr(key: bytes, iv: bytes, data: bytes) -> bytes:
    """加解密同一个函数：CTR 是对称的。"""
    return bytes(a ^ b for a, b in zip(data, _keystream(key, iv, len(data))))


def secret(key: str) -> bytes:
    import hashlib
    return hashlib.sha256(key.encode()).digest()
