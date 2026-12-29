// How long an Ogg Opus recording plays, counted from its packets: each one says its own length, and no decoder gets more out of
// it. AAC can't be counted like this without decoding it: ffmpeg plays 10 minutes from an .m4a whose every header says 15 seconds.
const PAGE = [0x4f, 0x67, 0x67, 0x53, 0];
const FLAG_CONTINUED = 1;
const FLAG_FIRST = 2;

const isPage = (b: Uint8Array, at: number) => PAGE.every((x, i) => b[at + i] === x);

// Milliseconds of one packet, from its first two bytes (RFC 6716, section 3.1).
function packetMs(toc: number, count: number): number {
	const config = toc >> 3;
	const frame =
		config < 12
			? [10, 20, 40, 60][config & 3]
			: config < 16
				? [10, 20][config & 1]
				: [2.5, 5, 10, 20][config & 3];
	return frame * ([1, 2, 2][toc & 3] ?? count & 63);
}

// Seconds of sound, or null for anything but one plain mono Ogg Opus stream with nothing before, between or after its pages.
export function oggSeconds(b: Uint8Array): number | null {
	const v = new DataView(b.buffer, b.byteOffset, b.byteLength);
	let pages = 0;
	let packets = 0;
	let ms = 0;
	// The latest time a page claims, which a player may show as the length.
	let last = 0n;
	let open = false;
	for (let at = 0; at < b.length; pages++) {
		if (at + 27 > b.length || !isPage(b, at)) return null;
		const flags = b[at + 5];
		// A packet cut off here, a second stream or another serial would make a decoder read other packets than these.
		if (!!(flags & FLAG_CONTINUED) !== open || !!(flags & FLAG_FIRST) !== (pages === 0))
			return null;
		if (v.getUint32(at + 14) !== v.getUint32(14)) return null;
		const time = v.getBigInt64(at + 6, true);
		if (time < -1n) return null;
		if (time > last) last = time;
		const sizes = b.subarray(at + 27, at + 27 + b[at + 26]);
		at += 27 + b[at + 26];
		for (const size of sizes) {
			if (!open) {
				if (
					packets === 0 &&
					// Version 1, one channel. The speech service can't open other versions.
					(size < 19 || tag(b, at) !== "OpusHead" || b[at + 8] !== 1 || b[at + 9] !== 1)
				)
					return null;
				if (packets === 1 && (size < 8 || tag(b, at) !== "OpusTags")) return null;
				if (packets > 1) {
					if (!size) return null;
					ms += packetMs(b[at], size > 1 ? b[at + 1] : 0);
				}
				packets++;
			}
			open = size === 255;
			at += size;
		}
		if (at > b.length) return null;
	}
	// A decoder that finds a page damaged looks for the next one inside it.
	let starts = 0;
	for (let i = b.indexOf(PAGE[0]); i >= 0; i = b.indexOf(PAGE[0], i + 1))
		if (isPage(b, i)) starts++;
	if (packets < 3 || starts !== pages) return null;
	return Math.max(ms / 1000, Number(last) / 48_000);
}

const tag = (b: Uint8Array, at: number) => String.fromCharCode(...b.subarray(at, at + 8));
