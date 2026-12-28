// Install tokens are "mt1.<install id>.<HMAC-SHA256 of 'mt1.<install id>'>", base64url, so checking one needs only the secret.
const PREFIX = "mt1";
const enc = new TextEncoder();

const b64url = (bytes: Uint8Array) =>
	btoa(String.fromCharCode(...bytes))
		.replace(/\+/g, "-")
		.replace(/\//g, "_")
		.replace(/=+$/, "");

function unb64url(s: string): Uint8Array | null {
	if (!/^[A-Za-z0-9_-]+$/.test(s)) return null;
	try {
		const bin = atob(s.replace(/-/g, "+").replace(/_/g, "/"));
		return Uint8Array.from(bin, (c) => c.charCodeAt(0));
	} catch {
		return null;
	}
}

const key = (secret: string) =>
	crypto.subtle.importKey("raw", enc.encode(secret), { name: "HMAC", hash: "SHA-256" }, false, [
		"sign",
		"verify",
	]);

export async function mint(secret: string): Promise<{ token: string; id: string }> {
	const id = b64url(crypto.getRandomValues(new Uint8Array(16)));
	const sig = new Uint8Array(
		await crypto.subtle.sign("HMAC", await key(secret), enc.encode(`${PREFIX}.${id}`)),
	);
	return { token: `${PREFIX}.${id}.${b64url(sig)}`, id };
}

// The install id, or null. crypto.subtle.verify compares in constant time.
export async function verify(secret: string, token: string): Promise<string | null> {
	const parts = token.split(".");
	if (parts.length !== 3 || parts[0] !== PREFIX || parts[1].length !== 22) return null;
	const sig = unb64url(parts[2]);
	if (!sig || sig.length !== 32) return null;
	const ok = await crypto.subtle.verify(
		"HMAC",
		await key(secret),
		sig,
		enc.encode(`${PREFIX}.${parts[1]}`),
	);
	return ok ? parts[1] : null;
}

// Stands in for a network's address: keyed, so it can't be looked up, and new each UTC day, so days can't be joined.
export async function networkHash(secret: string, network: string, day: string): Promise<string> {
	const mac = await crypto.subtle.sign("HMAC", await key(secret), enc.encode(`${day} ${network}`));
	return b64url(new Uint8Array(mac).slice(0, 16));
}

// What logs show instead of the install id.
export async function idHash(id: string): Promise<string> {
	const d = new Uint8Array(await crypto.subtle.digest("SHA-256", enc.encode(id)));
	return Array.from(d.slice(0, 6), (b) => b.toString(16).padStart(2, "0")).join("");
}
