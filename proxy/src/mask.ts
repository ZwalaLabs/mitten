// Masking for the stored copy of a turn only; the model always gets the real text.
// maskNumbers is a port of the app's Memory.maskNumbers (android/src/main/kotlin/com/askmitten/app/Memory.kt), kept exact and
// tested against the app's cases. maskStored is what the proxy stores with: it goes further, because a stored prompt holds
// whole screens and tool results, and it is built so that no input can make it slow (see maskText).

export const NUMBER = "[number]";
export const CODE = "[code]";
export const TOKEN = "[token]";
export const LINK = "(link hidden)";

// Digit groups joined by up to 3 characters that are neither letters nor digits are one number: "482 913", "48·29·13",
// "(482) 913", "4111 1111 1111 1111".
const JOINED = String.raw`\p{Nd}+(?:[^\p{L}\p{Nd}]{1,3}\p{Nd}+)*`;
const digits = new RegExp(JOINED, "gu");
const digit = /\p{Nd}/gu;
// A short code or PIN right after its word, with or without a space, all of its digit groups: "OTP123", "PIN 1 2 3", "cvv: 123".
const shortCode = new RegExp(
	String.raw`(?<!\p{L})((?:otps?|pins?|codes?|cvvs?|cvc|tan)[^\p{L}\p{Nd}]{0,3}(?:is\s+)?)` +
		JOINED,
	"giu",
);
const SEP = String.raw`(?:\s*(?:[:=]|->)|\s+-|-\s|\s+(?:is|ist|est|es|è|é|lautet|är|to)(?!\p{L}))+\s*`;
const given = new RegExp(
	String.raw`(?<!\p{L})(?:codes?|otps?|pins?|pwd|pass(?:words?|codes?|wort)?|cvvs?|verification|mot de passe|código|codice|kod|clave|tan)(?!\p{L})` +
		String.raw`(?:\s+\p{L}+){0,4}?` +
		SEP +
		String.raw`(\p{Nd}{1,4}(?:[ -]\p{Nd}{1,4})+|\S+)|(?<!\p{L})sign[ -]?in code\s+(\S+)`,
	"giud",
);

// Index loops rather than [...]+$ patterns, which backtrack quadratically on a long run of punctuation that isn't at the end.
const EDGE = new Set(".,!?;:()\"'«»*_");
const TAIL = new Set(".,!?;:)\"'*_");
function trimmed(s: string, set: Set<string>, front: boolean): [number, number] {
	let a = 0;
	let b = s.length;
	if (front) while (a < b && set.has(s[a])) a++;
	while (b > a && set.has(s[b - 1])) b--;
	return [a, b];
}
const trim = (s: string, set: Set<string>, front: boolean) => s.slice(...trimmed(s, set, front));

// Case matters here: "formal" or "ready" after "code:" is a word, "Kx-tRqM" or "XK4PD" is a code.
function codeLike(v: string): boolean {
	const t = trim(v, EDGE, true);
	if (t.length < 3) return false;
	return (
		/\p{Nd}/u.test(t) ||
		(/\p{Lu}/u.test(t.slice(1)) && /\p{Ll}/u.test(t)) ||
		/[^\p{L}\p{Nd}'’]/u.test(t) ||
		(t.length >= 4 && /^\p{Lu}+$/u.test(t))
	);
}

function maskGiven(text: string): string {
	let out = "";
	let at = 0;
	for (const m of text.matchAll(given)) {
		const i = m[1] !== undefined ? 1 : 2;
		const g = m[i];
		const span = m.indices?.[i];
		if (g === undefined || !span || !codeLike(g)) continue;
		out += text.slice(at, span[0]) + CODE;
		at = span[0] + trimmed(g, TAIL, false)[1];
	}
	return out + text.slice(at);
}

// A code or password after its word becomes [code], and every number of 4 or more digits becomes [number]. With a card
// number (13+ digits) in the text, every number goes. Numbers go first, so a code split into groups is masked whole.
export function maskNumbers(text: string): string {
	const groups = [...text.matchAll(digits)].map(
		(m) => [m, m[0].match(digit)?.length ?? 0] as const,
	);
	const card = groups.some(([, n]) => n >= 13);
	let out = "";
	let at = 0;
	for (const [m, n] of groups) {
		out += text.slice(at, m.index) + (n >= 4 || card ? NUMBER : m[0]);
		at = m.index + m[0].length;
	}
	return maskGiven(out + text.slice(at)).replace(shortCode, (_, word: string) => word + CODE);
}

// Memory.clean, except that line breaks stay: invisible format, tag, private-use and stray surrogate characters go, other
// control characters become spaces, and runs of spaces become one, so 482 and 913 split by a zero-width space or by a run
// of spaces are one number.
export function clean(s: string): string {
	return s
		.replace(/[\u{E0000}-\u{E007F}\p{Cf}\p{Co}\p{Cs}]/gu, "")
		.replace(/[^\P{Cc}\n]/gu, " ")
		.replace(/[^\S\n]+/gu, " ")
		.replace(/ ?\n[\n ]*/g, "\n");
}

// ---- The stored copy ----
//
// Every rule finds spans to hide in the cleaned text; overlapping spans merge, and the strongest label wins. The stored
// copy hides everything maskNumbers hides (appSpans replays it), and more. Each other rule's regex runs on windows of
// WINDOW characters, starting just after a space and reaching OVERLAP past each end, so a match that straddles two
// windows is still found whole. However a regex behaves on a long input, its work is bounded by the window, so masking is
// linear in the text's length. Matches are bounded too; a value, token or link that runs on past its bound is hidden to
// the end of its run.
//
// Known gaps, which still reach the stored copy:
// - digits spelled out or in CJK numerals;
// - a code typed one digit per tool call, or split across messages or across JSON fields with other values between;
// - a 3-digit code with no code word before it ("ending in 123"), and digits interleaved with letters ("4a8b2c");
// - a code after a word in another script ("验证码R7KXQ", "密码是hunter2"), unless it is a number of 4 or more digits;
// - up to 4 digits in brackets that start a line before a Latin letter ("[4829] is your code"), as a screen's element numbers do;
// - what `phone type` types when no screen in the turn shows a password field and the field's label doesn't say it is
//   secret in a language secretLabel knows;
// - a number of up to 3 digits under a plain "code" key in JSON ("code":429), far more often an error code.

const WINDOW = 2_000;
const OVERLAP = 256;
const LABELS = [NUMBER, CODE, TOKEN, LINK];
type Span = { s: number; e: number; p: number };

const SP = String.raw`[^\S\n]`;
// A value after its word: no spaces, quotes, brackets, commas or angle brackets ({"a":"code: X1","b":…} stops at X1),
// though it may sit in quotes or brackets ("R7KXQ", (hunter2), «R7KXQ»).
const VCHAR = String.raw`[^\s"'\x60<>\[\]{}(),;«»]`;
const VAL = `${VCHAR}{1,64}`;
const OPEN = String.raw`["'\x60«(\[{<*]{0,2}`;
const CLOSE = String.raw`["'\x60»)\]}>*]{0,2}`;
const isV = /[^\s"'`<>[\]{}(),;«»]/;
const DIG = String.raw`[\p{Nd}\p{No}]`;
// Digit groups join across up to 3 non-letters, or a run of dashes, dots or stars ("482 ----- 913").
const DSEP = String.raw`(?:[^\p{L}\p{Nd}\p{No}\n\x7F"]{1,3}|${SP}?[-\u00AC.\u00B7_*=~]{2,16}${SP}?)`;
const JOIN = `${DIG}+(?:${DSEP}${DIG}+)*`;
const countDigits = (s: string) => s.match(/[\p{Nd}\p{No}]/gu)?.length ?? 0;
const hasDigit = (s: string) => /[\p{Nd}\p{No}]/u.test(s);

// "Use code R7KXQ", "R7KXQ is your code", "Enter G7K-2PQ to verify": a word on its own is never a code here.
function strictCode(v: string): boolean {
	const t = trim(v, EDGE, true);
	return t.length >= 4 && t.length <= 10 && hasDigit(t);
}
// A value after a password word without a colon: "hunter2" or "Tr0ub4dor&3" is a value, "must" or "incorrect" is not.
function valueLike(v: string): boolean {
	const t = trim(v, EDGE, true);
	return (
		t.length >= 3 &&
		(hasDigit(t) ||
			/[^\p{L}\p{Nd}'’-]/u.test(t) ||
			(/\p{Lu}/u.test(t.slice(1)) && /\p{Ll}/u.test(t)))
	);
}

const TLDS = new Set(
	"com org net edu gov mil int io co me ly app dev ai test info biz xyz site online shop store page link gl gle sh to tv cc gg so ws fm am im is it in us uk ca au de fr es nl se no fi dk pl ru ch at be br mx jp cn kr sg hk tw nz za ae id my ph vn th tr ua ie pt gr cz hu ro il ar cl pe".split(
		" ",
	),
);
// Memory.hideLinks: a link with a query, a fragment, credentials, a long or numbered path, or a non-web scheme can sign
// someone in; a bare domain or one short path can't. Without a scheme, only a known top-level domain makes a link, so
// com.whatsapp/com.whatsapp.HomeActivity is a package name.
function hiddenLink(u: string): boolean {
	const t = trim(u, TAIL, false);
	const at = t.indexOf("://");
	const scheme = at > 0 ? t.slice(0, at).toLowerCase() : undefined;
	if (scheme !== undefined && scheme !== "http" && scheme !== "https") return true;
	const rest = at > 0 ? t.slice(at + 3) : t;
	const slash = rest.search(/[/?#]/);
	const authority = slash < 0 ? rest : rest.slice(0, slash);
	if (authority.includes("@")) return true;
	if (scheme === undefined && !/^www\./i.test(rest)) {
		const host = authority.replace(/:\d+$/, "").toLowerCase();
		if (!TLDS.has(host.slice(host.lastIndexOf(".") + 1))) return false;
	}
	if (slash < 0) return false;
	if (/[?#]/.test(rest.slice(slash))) return true;
	let path = rest.slice(slash + 1);
	while (path.startsWith("/")) path = path.slice(1);
	while (path.endsWith("/")) path = path.slice(0, -1);
	return path.length > 0 && (path.includes("/") || path.length > 16 || /\d/.test(path));
}

// Key names whose values are secrets whatever they look like, in JSON ({"newPassword":"…"}) or in text (API_KEY=…,
// "otp": "482"). The last word decides, so max_tokens, token_count, zip_code and keyCode are not secrets.
const SECRET = new Set(
	"password passwords passwd pwd pw pass passcode passcodes passphrase pin pins otp otps cvv cvc cvn secret secrets token tokens credential credentials apikey apikeys cardnumber pan ssn iban cookie cookies authorization auth verification sessionid sid mnemonic privatekey contraseña senha".split(
		" ",
	),
);
const KEY_BEFORE = new Set("api secret private access license encryption signing".split(" "));
const CODE_BEFORE = new Set(
	"otp verification verify sms auth security access backup recovery login pin fa mfa tfa confirmation reset".split(
		" ",
	),
);
const COUNTS = new Set(
	"max min num count total used remaining prompt completion cached reasoning limit".split(" "),
);
const CARD_PARTS = new Set(
	"number num no cvv cvc cvn exp expiry expiration security pan".split(" "),
);
const STEM =
	/pass|pw|pin|otp|cvv|cvc|cvn|secret|token|key|credential|code|card|pan|ssn|iban|auth|cookie|sid|session|verif|mnemonic|contrase|senha/i;
const keyWords = (k: string) =>
	k
		.replace(/([\p{Ll}\d])(\p{Lu})/gu, "$1 $2")
		.replace(/(\p{Lu}+)(\p{Lu}\p{Ll})/gu, "$1 $2")
		.toLowerCase()
		.split(/[^\p{L}]+/u)
		.filter(Boolean);
const secrets = new Map<string, boolean>();
function secretKey(k: string): boolean {
	if (k.length > 64 || !STEM.test(k)) return false;
	let r = secrets.get(k);
	if (r === undefined) {
		r = isSecret(keyWords(k));
		if (secrets.size < 4096) secrets.set(k, r);
	}
	return r;
}
function isSecret(w: string[]): boolean {
	if (w.length === 0 || w.some((x) => COUNTS.has(x))) return false;
	const last = w[w.length - 1];
	const prev = w[w.length - 2] ?? "";
	if (SECRET.has(last) || SECRET.has(w.join(""))) return true;
	if (last === "key" || last === "keys") return KEY_BEFORE.has(prev);
	if (last === "code" || last === "codes") return CODE_BEFORE.has(prev);
	return CARD_PARTS.has(last) && prev === "card";
}
// STEM, but a bare "code" is never a secret's key, so code: on its own doesn't start one.
const KEY_STEM = STEM.source.replace("|code|", String.raw`|[\p{L}\p{Nd}][_.\-]?codes?|`);
const lastWord = (k: string) => keyWords(k).pop() ?? "";
// "Password: required", "PIN: 4 digits": after these words, unquoted, and a colon, a plain word is a label's text, not
// a secret. After token, secret or key it is the secret.
const LABEL_WORDS = new Set(
	"password passwords pass passcode passphrase pin pins otp otps code codes verification cookie cookies".split(
		" ",
	),
);

type Rule = {
	re: RegExp;
	p: number;
	// Which group to hide; 0 for the whole match.
	group: number | ((m: RegExpExecArray) => number);
	// Whether a window can hold a match at all, so most rules skip most text without running.
	gate: (w: Win) => boolean;
	// Given the original text of the value, and of any group.
	keep?: (v: string, m: RegExpExecArray, g: (i: number) => string) => boolean;
	// Characters that continue the hidden value past the regex's bound.
	run?: RegExp;
	// Where the hidden value ends, for values that run past the regex's bound: a quoted string, a JSON array or object.
	end?: (t: string, s: number, e: number, m: RegExpExecArray) => number;
	tail?: boolean;
};

// The end of a quoted value (at its closing quote, or the end of the line) and of a bracketed one (after its closing
// bracket, however deep; with none, at the end of its line, or of the text when the bracket ends its line, as in
// pretty-printed JSON cut short).
function closeQuote(t: string, e: number, q: string): number {
	while (e < t.length && t[e] !== q && t[e] !== "\n") e += t[e] === "\\" ? 2 : 1;
	return Math.min(e, t.length);
}
function closeBracket(t: string, s: number): number {
	let depth = 0;
	let firstLine = true;
	let alone = true;
	for (let i = s; i < t.length; i++) {
		const c = t[i];
		if (c === "\n") {
			if (firstLine && !alone) return i;
			firstLine = false;
		} else if (c === '"') {
			i = closeQuote(t, i + 1, '"');
			if (t[i] === "\n") i--;
			alone = false;
		} else if (c === "[" || c === "{") depth++;
		else if ((c === "]" || c === "}") && --depth === 0) return i + 1;
		if (i > s && c !== " " && c !== "\t" && c !== "\r") alone = false;
	}
	return t.length;
}
const BARE = /[^\s,;&"'<>[\]{}()]/;
function runOf(t: string, e: number, re: RegExp): number {
	while (e < t.length && re.test(t[e])) e++;
	return e;
}
// A value in double quotes, single quotes, brackets or none, as groups q to q + 3.
const VALUE = String.raw`(?:"((?:[^"\\\n]|\\.){1,256})|'([^'\n]{1,256})|([\[{])|([^\s,;&"'<>\[\]{}()]{1,64}))`;
const valueEnd =
	(q: number) =>
	(t: string, s: number, e: number, m: RegExpExecArray): number =>
		m[q] !== undefined
			? closeQuote(t, e, '"')
			: m[q + 1] !== undefined
				? closeQuote(t, e, "'")
				: m[q + 2] !== undefined
					? closeBracket(t, s)
					: runOf(t, e, BARE);

const PW_WORDS = String.raw`pass(?:words?|codes?|wort|phrase)|passwd|pwd|pw|secret|mot de passe|contraseña|senha`;
const LINKCHAR = /[^\s"'`<>]/;
const TOKCHAR = /[a-z0-9+/=_-]/;
const DIGITS = (w: string) => /[0-9]/.test(w);
const WORDS = (w: string) =>
	/code|otp|pin|pass|pw|secret|key|cvv|cvc|tan|verif|sign|kod|clave|codice|código|contraseña|senha|enter|use|type|is/.test(
		w,
	);
const KEYCH = String.raw`[\p{L}\p{Nd}_.\-]`;
const first =
	(...gs: number[]) =>
	(m: RegExpExecArray) =>
		gs.find((g) => m[g] !== undefined) ?? gs[0];

// The regexes run on a stand-in for the text, lower-cased and one byte a character, so they need no case folding and
// scan fast. Each other character becomes one of the same class: a letter that folds to a Latin-1 one (ſ, K) becomes
// it, any other letter "µ" (so 点击https://… keeps its text and a token or link still starts after it), a digit "0", a
// dash "¬", a curly quote '"', a space " ", and anything else "¤" (a combining mark too, so the keycap 4️⃣ is a 4 and a
// separator). Superscript digits in Latin-1 become "0" too. Values are read from the text itself. The letters above
// Latin-1 that fold to one in it, as the app's case-insensitive regexes fold them: ſ, the Kelvin sign, the angstrom
// sign, capital ß and Ÿ.
const FOLD: Record<string, string> = {
	"\u017F": "s",
	"\u212A": "k",
	"\u212B": "\u00E5",
	"\u1E9E": "\u00DF",
	"\u0178": "\u00FF",
};
// One pass a class, with a fixed replacement rather than a function, which is several times faster on text of many
// distinct characters; a character outside the Basic Multilingual Plane is two code units, so two of its stand-in.
const STAND: [RegExp, string][] = (
	[
		[String.raw`\p{L}`, "\u00B5"],
		[String.raw`[\p{Nd}\p{No}]`, "0"],
		[String.raw`\p{Pd}`, "\u00AC"],
		[String.raw`\s`, " "],
		[String.raw`[\p{Pi}\p{Pf}]`, '"'],
		[String.raw`[^\0-\xFF]`, "\u00A4"],
	] as const
).flatMap(([c, k]): [RegExp, string][] => [
	[new RegExp(String.raw`(?![\0-\xFF])(?=[\0-\uFFFF])${c}`, "gu"), k],
	[new RegExp(String.raw`(?=[\u{10000}-\u{10FFFF}])${c}`, "gu"), k + k],
]);
function standIn(t: string): string {
	for (const [re, k] of STAND) t = t.replace(re, k);
	return t;
}

// A string built from a two-byte one stays two-byte in V8 even when every character fits in one; String.fromCharCode
// makes a one-byte string.
function oneByte(t: string): string {
	let out = "";
	const codes: number[] = [];
	for (let i = 0; i < t.length; i += 8_192) {
		codes.length = 0;
		for (let j = i; j < Math.min(t.length, i + 8_192); j++) codes.push(t.charCodeAt(j));
		out += String.fromCharCode(...codes);
	}
	return out;
}

function keyed(key: string): Rule {
	return {
		re: new RegExp(key + VALUE, "dgmu"),
		p: 1,
		group: first(3, 4, 5, 6),
		gate: (w) => /[:=]|%3d/.test(w.w) && STEM.test(w.w),
		keep: (v, m, g) => {
			if (!secretKey(g(2)) || /^(?:true|false|null)$/.test(v)) return false;
			const label =
				m[6] !== undefined &&
				!m[1] &&
				/^\s?:/.test(m[0].slice(m[2].length)) &&
				LABEL_WORDS.has(lastWord(g(2)));
			return !label || valueLike(v);
		},
		end: valueEnd(3),
	};
}
const secretLabel = (l: string) =>
	l.length <= 200 &&
	(secretKey(l) ||
		/(?<!\p{L})(?:pass(?!enger|age|ive)\p{L}*|pwd|pins?|kennwort|contraseña|senha|mot de passe|otp|cvv|cvc)(?!\p{L})/iu.test(
			l,
		));

const rules: Rule[] = [
	{
		re: new RegExp(
			String.raw`(?<![\w@.+\-])(?:[a-z][a-z0-9+.\-]{0,20}:\/\/[^\s"'<>\x60]{1,256}|www\.[^\s"'<>\x60]{1,256}|(?:[a-z0-9._\-]{1,64}(?::[^\s@/"'<>]{1,64})?@)?[a-z0-9\-]{1,63}(?:\.[a-z0-9\-]{1,63}){1,8}(?::\d{1,5})?[/?#][^\s"'<>\x60]{0,256})`,
			"gu",
		),
		p: 3,
		group: 0,
		gate: (w) => /[/?#]|www\./.test(w.w),
		keep: hiddenLink,
		run: LINKCHAR,
		tail: true,
	},
	// Starting only where a token can start, so "eyJ" repeated is one try, not one for each.
	{
		re: /(?<![\w-])eyj[\w-]{4,200}\.[\w-]{2,200}\.[\w-]{0,200}/gu,
		p: 2,
		group: 0,
		gate: (w) => w.w.includes("eyj"),
		run: /[\w.-]/,
	},
	{
		re: /(?<!\p{L})bearer[^\S\n]+([a-z0-9._~+/=-]{8,200})/dgu,
		p: 2,
		group: 1,
		gate: (w) => w.w.includes("bearer"),
		run: TOKCHAR,
	},
	// API keys, base32 and base64 secrets, hashes: 16 or more key characters with a part mixing letters and digits, or a
	// known key prefix. some_text_without_spaces_0 and skateboarding-is-fun-2 are words.
	{
		re: /(?<![a-z0-9+/=_-])[a-z0-9+/=_-]{16,200}/gu,
		p: 2,
		group: 0,
		gate: (w) => w.digits || /[spr]k[-_]|gh[opsu]_|xox|akia|aiza/.test(w.w),
		keep: (v) =>
			(/^[spr]k[-_]/.test(v) && /\d|[a-z][A-Z]|[A-Z][a-z]/.test(v.slice(3))) ||
			/^(?:gh[opsu]_|xox[a-z]-|AKIA[0-9A-Z]{12}|AIza)/.test(v) ||
			v.split(/[-_+/=]/).some((x) => /\d/.test(x) && /[A-Za-z]/.test(x)),
		run: TOKCHAR,
	},
	{
		re: new RegExp(
			String.raw`(?<!\p{L})(?:codes?|otps?|pins?|${PW_WORDS}|pass|key|cvvs?|verification|código|codice|kod|clave|tan)(?!\p{L})` +
				String.raw`(?:${SP}\p{L}{1,32}){0,4}?` +
				String.raw`(?:\s?(?:[:=]|->)|\s-|-\s|\s(?:is|ist|est|es|è|é|lautet|är|to)(?!\p{L}))+\s?${OPEN}` +
				String.raw`(\p{Nd}{1,4}(?:[ -]\p{Nd}{1,4})+|${VAL})|(?<!\p{L})sign[ -]?in code\s${OPEN}(${VAL})`,
			"gud",
		),
		p: 1,
		group: first(1, 2),
		gate: (w) => w.words,
		keep: codeLike,
		run: isV,
		tail: true,
	},
	{
		re: new RegExp(
			String.raw`(?<!\p{L})(?:otps?|pins?|codes?|cvvs?\d?|cvc|tan)[^\p{L}\p{Nd}\p{No}]{0,3}(?:is\s)?(${JOIN})`,
			"gud",
		),
		p: 1,
		group: 1,
		gate: (w) => w.digits && w.words,
	},
	{
		re: new RegExp(
			String.raw`(?<!\p{L})(?:${PW_WORDS})(?!\p{L})(\s?(?:[:=]|->)\s?|\s(?:is\s)?)(${OPEN})(\p{Nd}{1,4}(?:[ -]\p{Nd}{1,4})+|${VAL})`,
			"gud",
		),
		p: 1,
		group: 3,
		gate: (w) => w.words,
		keep: (v, m) => (/[:=>]/.test(m[1] ?? "") || m[2] ? /[\p{L}\p{Nd}]/u.test(v) : valueLike(v)),
		run: isV,
		tail: true,
	},
	{
		re: new RegExp(String.raw`(?<!\p{L})(?:codes?|otps?|tan|pins?|cvvs?)\s${OPEN}(${VAL})`, "gud"),
		p: 1,
		group: 1,
		gate: (w) => w.digits && w.words,
		keep: strictCode,
		tail: true,
	},
	{
		re: new RegExp(
			String.raw`(?<![^\s"'(\[{<«*\x60])${OPEN}(${VAL})${CLOSE}\sis\s(?:your|the)(?:${SP}\p{L}{1,32}){0,4}?${SP}(?:codes?|otps?|pins?|passwords?|passcodes?|tan)(?!\p{L})`,
			"gud",
		),
		p: 1,
		group: 1,
		gate: (w) => w.digits && w.words,
		keep: strictCode,
		tail: true,
	},
	{
		re: new RegExp(
			String.raw`(?<!\p{L})(?:enter|use|type)\s${OPEN}(${VAL})${CLOSE}\sto\s(?:verify|sign|log|confirm|continue|complete)(?!\p{L})`,
			"gud",
		),
		p: 1,
		group: 1,
		gate: (w) => w.digits && w.words,
		keep: strictCode,
		tail: true,
	},
	// A secret's key and its value, in JSON that didn't parse (cut, or inside other text), code, a query or a form:
	// "password":"hunter2", {'otp': 482}, API_KEY=…, ?pin=482, pin%3D482, "new password": "hunter2". The value is hidden to
	// its end, a JSON array or object whole.
	keyed(
		String.raw`(?<!${KEYCH})(["']?)(?=${KEYCH}{0,40}?(?:${KEY_STEM}))(${KEYCH}{1,40})\1\s?(?:[:=]|%3d)\s?`,
	),
	keyed(
		String.raw`(["'])(?=[^"'\n]{0,60}?(?:${KEY_STEM}))((?:${KEYCH}{1,40} ){1,3}${KEYCH}{1,40})\1\s?[:=]\s?`,
	),
	// A header that carries a credential hides the rest of its line; a cookie header's value has a name=value pair, so
	// "Cookie: chocolate chip" is about a cookie.
	{
		re: /(?<![^\n])[ "']?(?:(?:set-)?cookie["']?\s?:\s?(?=[^\n=]{0,256}=)|(?:(?:proxy-)?authorization|(?:x-)?api-key|x-auth-token|x-access-token)["']?\s?:\s?)([^\n])/dgu,
		p: 1,
		group: 1,
		gate: (w) => /cookie|authorization|api-key|-token/.test(w.w),
		run: /[^\n]/,
	},
	// <input name="password" value="hunter2">
	{
		re: new RegExp(
			String.raw`(?<!\p{L})name\s?=\s?["']?(${KEYCH}{1,40})["']?[^<>\n]{0,200}?(?<!\p{L})value\s?=\s?(?:"([^"\n]{1,256})|'([^'\n]{1,256})|([^\s"'<>]{1,256}))`,
			"dgu",
		),
		p: 1,
		group: first(2, 3, 4),
		gate: (w) => w.w.includes("value"),
		keep: (_, __, g) => secretKey(g(1)),
		end: (t, _, e, m) =>
			m[2] !== undefined
				? closeQuote(t, e, '"')
				: m[3] !== undefined
					? closeQuote(t, e, "'")
					: runOf(t, e, /[^\s"'<>]/),
	},
	// phone type "Password" "hunter2": typed into a field its label says is secret, whatever the screen showed.
	{
		re: new RegExp(
			String.raw`(?<![\p{L}\\])type\s+(?:\d{1,4}\s+)?"((?:[^"\\\n]|\\.){1,200})"\s+(?:"((?:[^"\\\n]|\\.){1,256})|'([^'\n]{1,256})|([^\s"']{1,256}))`,
			"dgu",
		),
		p: 1,
		group: first(2, 3, 4),
		gate: (w) => w.w.includes("type"),
		keep: (_, __, g) => secretLabel(g(1)),
		end: (t, _, e, m) =>
			m[2] !== undefined
				? closeQuote(t, e, '"')
				: m[3] !== undefined
					? closeQuote(t, e, "'")
					: runOf(t, e, /[^\s"']/),
	},
];
const numbers = new RegExp(JOIN, "gu");

// maskNumbers, replayed on the stand-in so it is fast, as spans of the text. Each step runs on the text the step before
// left ("482 913" is "[number]" when the code rule runs), so spans found on a later step map back through each earlier
// one. A screen's element numbers are the only difference (see maskText).
type Seg = [ds: number, de: number, os: number, oe: number];
function back(segs: Seg[], p: number, end: boolean): number {
	const q = end ? p - 1 : p;
	let lo = 0;
	let hi = segs.length - 1;
	let k = -1;
	while (lo <= hi) {
		const mid = (lo + hi) >> 1;
		if (segs[mid][0] <= q) {
			k = mid;
			lo = mid + 1;
		} else hi = mid - 1;
	}
	if (k < 0) return p;
	const [, de, os, oe] = segs[k];
	if (q < de) return end ? oe : os;
	return p - de + oe;
}
function replaced(src: string, spans: [number, number][], label: string): [string, Seg[]] {
	if (spans.length === 0) return [src, []];
	const segs: Seg[] = [];
	let out = "";
	let at = 0;
	for (const [s, e] of spans) {
		out += src.slice(at, s);
		segs.push([out.length, out.length + label.length, s, e]);
		out += label;
		at = e;
	}
	return [out + src.slice(at), segs];
}
const appDigits = new RegExp(digits.source, "gu");
const appGiven = new RegExp(given.source, "gud");
const appShort = new RegExp(shortCode.source, "gu");
const APP_WORDS = /code|otp|pin|pwd|pass|cvv|cvc|verification|código|codice|kod|clave|tan|sign/;
function appSpans(t: string, text: string, spans: Span[]) {
	if (!/[0-9]/.test(t) && !APP_WORDS.test(t)) return;
	const hidden: [number, number][] = [];
	const short: number[] = [];
	let card = false;
	appDigits.lastIndex = 0;
	for (let m = appDigits.exec(t); m; m = appDigits.exec(t)) {
		const n = m[0].length < 4 ? 1 : countDigits(m[0]);
		if (n >= 4) hidden.push([m.index, m.index + m[0].length]);
		else short.push(m.index, m.index + m[0].length);
		if (n >= 13) card = true;
	}
	if (card) {
		for (let i = 0; i < short.length; i += 2) hidden.push([short[i], short[i + 1]]);
		hidden.sort((x, y) => x[0] - y[0]);
	}
	for (const [s, e] of hidden) spans.push({ s, e, p: 0 });
	if (!APP_WORDS.test(t)) return;
	const [u1, segs1] = replaced(t, hidden, NUMBER);
	const [o1] = replaced(text, hidden, NUMBER);
	const coded: [number, number][] = [];
	appGiven.lastIndex = 0;
	for (let m = appGiven.exec(u1); m; m = appGiven.exec(u1)) {
		const at = m.indices?.[m[1] !== undefined ? 1 : 2];
		if (!at) continue;
		const g = o1.slice(at[0], at[1]);
		if (!codeLike(g)) continue;
		const e = at[0] + trimmed(g, TAIL, false)[1];
		if (e <= at[0]) continue;
		coded.push([at[0], e]);
		spans.push({ s: back(segs1, at[0], false), e: back(segs1, e, true), p: 1 });
	}
	const [u2, segs2] = replaced(u1, coded, CODE);
	appShort.lastIndex = 0;
	for (let m = appShort.exec(u2); m; m = appShort.exec(u2)) {
		const s = m.index + m[1].length;
		const e = m.index + m[0].length;
		spans.push({
			s: back(segs1, back(segs2, s, false), false),
			e: back(segs1, back(segs2, e, true), true),
			p: 1,
		});
	}
}

// A window: matches starting in [a, a + WINDOW) count; the regex sees w, from ws (just after a space or line break when
// one is near) to OVERLAP past the end.
type Win = { a: number; ws: number; w: string; digits: boolean; words: boolean };
function windows(t: string): Win[] {
	const out: Win[] = [];
	for (let a = 0; a < t.length; a += WINDOW) {
		let ws = Math.max(0, a - OVERLAP);
		for (let i = ws, stop = Math.max(0, ws - OVERLAP); i > stop; i--)
			if (t[i - 1] === " " || t[i - 1] === "\n") {
				ws = i;
				break;
			}
		const w = t.slice(ws, Math.min(t.length, a + WINDOW + OVERLAP));
		out.push({ a, ws, w, digits: DIGITS(w), words: WORDS(w) });
	}
	return out;
}

// exec on the shared regex rather than matchAll, which copies the regex on every call.
function find(
	wins: Win[],
	re: RegExp,
	gate: (w: Win) => boolean,
	f: (m: RegExpExecArray, at: number) => void,
) {
	for (const win of wins) {
		if (!gate(win)) continue;
		re.lastIndex = 0;
		for (let m = re.exec(win.w); m; m = re.exec(win.w)) {
			const s = win.ws + m.index;
			if (s >= win.a + WINDOW) break;
			if (win.a > 0 && s + m[0].length <= win.a) continue;
			f(m, win.ws);
		}
	}
}

function maskText(text: string): string {
	if (!text) return text;
	// A screen's element numbers ("[12] button …" at the start of a line) aren't digits of any number. DEL can't be in
	// cleaned text, so it stands in for them.
	let t = text
		.replace(/[A-Z\u00C0-\u00D6\u00D8-\u00DE]+/g, (u) => u.toLowerCase())
		.replace(/[\u017F\u212A\u212B\u1E9E\u0178]/g, (c) => FOLD[c])
		.replace(/[\u00B2\u00B3\u00B9\u00BC-\u00BE]/g, "0")
		.replace(
			/^( ?\[)([0-9]{1,4})(?=\] [a-z])/gm,
			(_, open: string, n: string) => open + "\x7F".repeat(n.length),
		);
	if (/[^\0-\xFF]/.test(t)) t = oneByte(standIn(t));
	const wins = windows(t);
	const spans: Span[] = [];
	appSpans(t, text, spans);
	const short: number[] = [];
	let card = false;
	find(
		wins,
		numbers,
		(w) => w.digits,
		(m, at) => {
			const n = m[0].length < 4 ? 1 : countDigits(m[0]);
			if (n >= 4) spans.push({ s: at + m.index, e: at + m.index + m[0].length, p: 0 });
			else short.push(at + m.index, at + m.index + m[0].length);
			if (n >= 13) card = true;
		},
	);
	if (card)
		for (let i = 0; i < short.length; i += 2) spans.push({ s: short[i], e: short[i + 1], p: 0 });
	for (const r of rules) {
		let reach = 0;
		find(wins, r.re, r.gate, (m, at) => {
			const g = typeof r.group === "number" ? r.group : r.group(m);
			const idx = g === 0 ? [m.index, m.index + m[0].length] : m.indices?.[g];
			if (m[g] === undefined || !idx) return;
			const s = at + idx[0];
			let e = at + idx[1];
			if (
				r.keep &&
				!r.keep(text.slice(s, e), m, (i) => {
					const x = m.indices?.[i];
					return x ? text.slice(at + x[0], at + x[1]) : "";
				})
			)
				return;
			if ((r.run || r.end) && e >= reach) {
				e = r.end ? r.end(t, s, e, m) : runOf(t, e, r.run as RegExp);
				reach = e;
			}
			if (r.tail) e = s + trimmed(text.slice(s, e), TAIL, false)[1];
			if (e > s) spans.push({ s, e, p: r.p });
		});
	}
	if (spans.length === 0) return text;
	spans.sort((x, y) => x.s - y.s);
	let out = "";
	let at = 0;
	for (let i = 0; i < spans.length;) {
		let { s, e, p } = spans[i++];
		while (i < spans.length && spans[i].s < e) {
			e = Math.max(e, spans[i].e);
			p = Math.max(p, spans[i++].p);
		}
		out += text.slice(at, s) + LABELS[p];
		at = e;
	}
	return out + text.slice(at);
}

// The text a `phone type` command types, for a turn whose screen shows a password field: phone type 3 "hunter2". Only
// a `type` that starts the command, the line or a `phone do` step, so "What type of pizza" is not one.
const typedText =
	/(?<=^|\n|phone\s+|(?:\bdo|['"])\s+['"])(type(?:\s+(?:\d{1,4}|"(?:[^"\\\n]|\\.){0,1000}"(?=\s+["'])))?\s+)("(?:[^"\\\n]|\\.)*"?|'[^'\n]*'?|[^\s"'][^\n']*)/gu;
const hideTyped = (s: string) => s.replace(typedText, (_, head: string) => `${head}"${CODE}"`);

// {"field":"password","value":"…"}: a name of a secret next to its value.
const NAME_KEYS = new Set(["field", "name", "label", "type", "id", "hint", "for", "key", "k"]);
const VALUE_KEYS = new Set(["value", "text", "input", "content", "data", "val", "v"]);
const MAX_DEPTH = 64;

// A key stays as it is unless it could hold a number or a token, and two keys never become one. A short key needs only
// its numbers hidden, which is much cheaper than masking it as text: an object can have thousands of keys.
const numbersOnly = (k: string) => k.replace(appDigits, (m) => (countDigits(m) >= 4 ? NUMBER : m));
function entries(
	x: object,
	f: (k: string, y: unknown, key: string) => unknown,
): Record<string, unknown> {
	const out: Record<string, unknown> = Object.create(null);
	const taken = new Set(Object.keys(x));
	const next = new Map<string, number>();
	for (const [k, y] of Object.entries(x)) {
		taken.delete(k);
		const masked = k.length > 24 ? maskStored(k) : countDigits(k) >= 4 ? numbersOnly(k) : k;
		let key = masked;
		if (key !== k) {
			let i = next.get(masked) ?? 2;
			while (taken.has(key)) key = `${masked} ${i++}`;
			next.set(masked, i);
		}
		taken.add(key);
		out[key] = f(k, y, key);
	}
	return out;
}

function hideAll(x: unknown, depth: number): unknown {
	if (depth > MAX_DEPTH) throw new RangeError("depth");
	if (Array.isArray(x)) return x.map((y) => hideAll(y, depth + 1));
	if (x && typeof x === "object") return entries(x, (_, y) => hideAll(y, depth + 1));
	return x === "" || x === null || typeof x === "boolean" ? x : CODE;
}

// JSON: the values are masked and the JSON stays valid. Short digit-only values next to each other ({"a":"482","b":"913"},
// ["4","8","2"]) count as one number, and a value right after a secret's name (["PIN","4821"]) is hidden.
function maskValue(v: unknown, typed: boolean): string {
	const memo = new Map<string, string>();
	const masked = (x: string) => {
		let r = memo.get(x);
		if (r === undefined) {
			r = maskStored(typed ? hideTyped(x) : x);
			if (x.length <= 256 && memo.size < 1024) memo.set(x, r);
		}
		return r;
	};
	const leaves: { digits: number; name: boolean; s: string; put: (y: unknown) => void }[] = [];
	const walk = (x: unknown, put: (y: unknown) => void, depth: number, card: boolean): unknown => {
		if (depth > MAX_DEPTH) throw new RangeError("depth");
		if (typeof x === "string" || typeof x === "number") {
			const s = String(x);
			const n = countDigits(s);
			leaves.push({
				digits: n && !/\p{L}/u.test(s) ? n : 0,
				name: typeof x === "string" && secretKey(s),
				s,
				put,
			});
			return typeof x === "string" ? masked(x) : n >= 4 ? NUMBER : x;
		}
		if (Array.isArray(x)) {
			const out: unknown[] = [];
			x.forEach((y, i) => (out[i] = walk(y, (z) => (out[i] = z), depth + 1, card)));
			return out;
		}
		if (x && typeof x === "object") {
			const o = x as Record<string, unknown>;
			const named = Object.entries(o).some(
				([k, y]) => NAME_KEYS.has(k.toLowerCase()) && typeof y === "string" && secretKey(y),
			);
			const out = entries(o, (k, y, key) => {
				if (
					secretKey(k) ||
					(named && VALUE_KEYS.has(k.toLowerCase())) ||
					(card && keyWords(k).some((x) => CARD_PARTS.has(x))) ||
					(typeof y === "string" && /session/i.test(k) && lastWord(k) === "session")
				)
					return hideAll(y, depth + 1);
				return walk(
					y,
					(z) => (out[key] = z),
					depth + 1,
					/card/i.test(k) && /^cards?$/.test(lastWord(k)),
				);
			});
			return out;
		}
		return x;
	};
	const out = walk(v, () => {}, 0, false);
	for (let i = 0; i + 1 < leaves.length; i++)
		if (leaves[i].name && (leaves[i + 1].digits > 0 || codeLike(leaves[i + 1].s)))
			leaves[i + 1].put(CODE);
	for (let i = 0; i < leaves.length;) {
		let j = i;
		let n = 0;
		while (j < leaves.length && leaves[j].digits > 0) n += leaves[j++].digits;
		if (n >= 4) for (let k = i; k < j; k++) leaves[k].put(NUMBER);
		i = Math.max(j, i + 1);
	}
	return JSON.stringify(out);
}

function asJson(raw: string, typed = false): string | undefined {
	// Ending in the bracket it starts with, so ["[abc", …] doesn't parse each value only to throw.
	const a = raw.trimStart()[0] ?? "";
	const z = raw.trimEnd().at(-1);
	if (a === "[" ? z !== "]" : a === "{" ? z !== "}" : !/["0-9tfn-]/.test(a)) return undefined;
	let v: unknown;
	try {
		v = JSON.parse(raw);
	} catch {
		return undefined;
	}
	try {
		return maskValue(v, typed);
	} catch {
		return undefined;
	}
}

// Text, or JSON (a tool result or minified API response) whose values are masked one by one.
export function maskStored(text: string): string {
	// Nothing of 3 characters or fewer is masked: no number of 4 digits, code after its word, link or token fits.
	if (text.length < 4) return clean(text);
	const t = clean(text);
	const first = t.trimStart()[0];
	if (first === "{" || first === "[") {
		const j = asJson(t);
		if (j !== undefined) return j;
	}
	return maskText(t);
}

// Tool-call arguments: JSON when they parse, text otherwise. With typed, the text of a `phone type` is hidden too.
export function maskJson(raw: string, typed = false): string {
	return asJson(raw, typed) ?? maskText(clean(typed ? hideTyped(raw) : raw));
}
