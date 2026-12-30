const DEFAULT_BOOK = 'default';

let books = [];
let currentBook = null;
let cards = [];
let selectedFile = null;
// the label the list is narrowed to, of those the open book's contacts have, or null for all
let currentLabel = null;
// the open book couldn't be read: its list says so, rather than looking empty
let loadFailed = false;
// the open book is still being read: nothing is listed, so nothing of the book before it is
// shown, searched or acted on as this one's
let loading = false;
// counts each opening of a book, so a load that answers after a later one began is passed over
let loadToken = 0;
// the open book's list being read again behind what is shown, which an action finishing meanwhile
// can't rely on either
let relisting = 0;
// counts what the user opens in the detail pane, so an action that finishes later redraws the
// pane only if it still shows what the action started from, and leaves alone what they opened
let paneVersion = 0;

// ------------------------------------------------------------------ vCard

// the start or the end of a card, whatever a file has around it: a byte order mark, spaces
function delimiter(line) {
	let upper = line.replace(/^\uFEFF/, '').trim().toUpperCase();
	return upper == 'BEGIN:VCARD' || upper == 'END:VCARD' ? upper : null;
}

function unfold(text) {
	let lines = [];
	let softBreak = false;
	for (let line of text.split(/\r\n|\r|\n/)) {
		if (softBreak && delimiter(line) != null)
			// a value whose last line ends in =, with nothing after it, ends with the card
			lines[lines.length - 1] = lines[lines.length - 1].slice(0, -1);
		if (softBreak && delimiter(line) == null)
			// a quoted-printable value goes on after a line ending in =, with nothing in front
			lines[lines.length - 1] = lines[lines.length - 1].slice(0, -1) + line;
		else if ((line.startsWith(' ') || line.startsWith('\t')) && lines.length > 0)
			lines[lines.length - 1] += line.substring(1);
		else if (line.length > 0)
			lines.push(line);
		let last = lines[lines.length - 1];
		softBreak = last != null && last.endsWith('=') && /QUOTED-PRINTABLE/i.test(last.substring(0, last.indexOf(':') + 1));
	}
	return lines;
}

// splits on a separator, ignoring any inside double quotes
function splitOutsideQuotes(s, sep) {
	let parts = [], current = '', quoted = false;
	for (let c of s) {
		if (c == '"') quoted = !quoted;
		if (c == sep && !quoted) { parts.push(current); current = ''; }
		else current += c;
	}
	parts.push(current);
	return parts;
}

function parseLine(raw) {
	let quoted = false, colon = -1;
	for (let i = 0; i < raw.length; i++) {
		if (raw[i] == '"') quoted = !quoted;
		if (raw[i] == ':' && !quoted) { colon = i; break; }
	}
	if (colon < 0)
		return null;
	let head = splitOutsideQuotes(raw.substring(0, colon), ';');
	let fullName = head[0];
	let dot = fullName.indexOf('.');
	let params = head.slice(1).map(p => {
		let eq = p.indexOf('=');
		// a bare parameter is a vCard 2.1/3.0 shorthand for TYPE
		if (eq < 0)
			return {key: 'TYPE', values: [p]};
		let key = p.substring(0, eq).toUpperCase();
		let values = splitOutsideQuotes(p.substring(eq + 1), ',').map(v => v.replace(/^"|"$/g, ''));
		// TYPE="voice,cell" is the same list as TYPE=voice,cell
		return {key: key, values: key == 'TYPE' ? values.flatMap(v => v.split(',')) : values};
	});
	return {group: dot < 0 ? '' : fullName.substring(0, dot),
		name: (dot < 0 ? fullName : fullName.substring(dot + 1)).toUpperCase(),
		params: params, value: raw.substring(colon + 1), raw: raw};
}

// vCard 2.1 writes any value that isn't plain ASCII as quoted-printable, as Android's own
// contacts export does, and this app reads and writes plain text. Such a value is decoded once,
// as the card is read, and the card becomes a 3.0 one, the version without quoted-printable.
// Each value is written back the 3.0 way for what it is: a link as it was, the parts of a
// structured value or the items of a list each escaped on their own, so a ; or a , inside one
// stays part of it. Android's own X- properties are structured too.
const STRUCTURED = ['N', 'ADR', 'ORG'];
const LISTS = ['CATEGORIES', 'NICKNAME'];
const URIS = ['URL', 'PHOTO', 'LOGO', 'SOUND', 'KEY', 'SOURCE', 'MEMBER', 'IMPP', 'GEO', 'CALURI', 'CALADRURI', 'FBURL'];

function isQuotedPrintable(p) {
	return p.params.some(x => (x.key == 'ENCODING' || x.key == 'TYPE') && x.values.some(v => v.toUpperCase() == 'QUOTED-PRINTABLE'));
}

function decodeQuotedPrintable(s, charset) {
	let bytes = [];
	let encoder = new TextEncoder();
	// by character rather than by UTF-16 unit, so one left as it was outside the BMP stays whole
	let chars = Array.from(s);
	for (let i = 0; i < chars.length; i++) {
		let hex = (chars[i + 1] || '') + (chars[i + 2] || '');
		if (chars[i] == '=' && /^[0-9A-Fa-f]{2}$/.test(hex)) {
			bytes.push(parseInt(hex, 16));
			i += 2;
		} else {
			bytes.push(...encoder.encode(chars[i]));
		}
	}
	let decoder;
	try {
		decoder = new TextDecoder(charset || 'utf-8');
	} catch (e) {
		decoder = new TextDecoder('utf-8');
	}
	return decoder.decode(new Uint8Array(bytes));
}

// splits on a separator that isn't escaped with a backslash
function splitUnescaped(s, sep) {
	let parts = [], current = '';
	for (let i = 0; i < s.length; i++) {
		if (s[i] == '\\' && i + 1 < s.length) { current += s[i] + s[i + 1]; i++; }
		else if (s[i] == sep) { parts.push(current); current = ''; }
		else current += s[i];
	}
	parts.push(current);
	return parts;
}

// a piece of a decoded 2.1 value, written the 3.0 way: 2.1 escapes only a separator that isn't one
function from21(text) {
	return escapeText(text.replace(/\\([;,])/g, '$1'));
}

// decoded whole, and only then split: an exporter that encodes every byte, as Android's does,
// encodes the separators too
function plainValue(p, charset) {
	let text = decodeQuotedPrintable(p.value, charset);
	if (URIS.includes(p.name) || p.params.some(x => x.key == 'VALUE' && x.values.some(v => v.toLowerCase() == 'uri')))
		return text;
	if (STRUCTURED.includes(p.name) || p.name.startsWith('X-'))
		return splitUnescaped(text, ';').map(from21).join(';');
	if (LISTS.includes(p.name))
		return splitUnescaped(text, ',').map(from21).join(',');
	return from21(text);
}

// 2.1 shorthands written the 3.0 way: a bare TEL;CELL as TYPE=CELL, ENCODING=BASE64 as b
function as30(p) {
	let params = p.params.map(x => x.key == 'ENCODING' && x.values.some(v => v.toUpperCase() == 'BASE64') ? {key: 'ENCODING', values: ['b']} : x);
	return parseLine(line(p.group, p.name, params, p.value));
}

function plainProps(props) {
	let decoded = false;
	let out = props.map(p => {
		if (! isQuotedPrintable(p))
			return p;
		decoded = true;
		let charset = (p.params.find(x => x.key == 'CHARSET') || {values: []}).values[0];
		let params = p.params.filter(x => x.key != 'ENCODING' && x.key != 'CHARSET')
			.map(x => x.key != 'TYPE' ? x : {key: 'TYPE', values: x.values.filter(v => v.toUpperCase() != 'QUOTED-PRINTABLE')})
			.filter(x => x.values.length > 0);
		return parseLine(line(p.group, p.name, params, plainValue(p, charset)));
	});
	let version = out.find(p => p.name == 'VERSION');
	if (! decoded || (version && version.value.trim() != '2.1'))
		return out;
	return out.map(p => p.name == 'VERSION' ? parseLine('VERSION:3.0') : as30(p));
}

function parseCards(text) {
	let result = [], current = null, nested = 0;
	for (let line of unfold(text)) {
		let upper = delimiter(line);
		if (nested > 0) {
			// vCard 2.1's AGENT holds a card of its own, inside this one, which is passed over
			nested += upper == 'BEGIN:VCARD' ? 1 : upper == 'END:VCARD' ? -1 : 0;
		} else if (upper == 'BEGIN:VCARD') {
			let last = current != null ? current[current.length - 1] : null;
			if (last != null && last.name == 'AGENT' && ! last.value.trim()) {
				nested = 1;
				continue;
			}
			// one cut short, with no END:VCARD before the next, is read as far as it goes
			if (current != null && current.length > 0)
				result.push({props: plainProps(current)});
			current = [];
		} else if (upper == 'END:VCARD') {
			if (current != null)
				result.push({props: plainProps(current)});
			current = null;
		} else if (current != null) {
			let prop = parseLine(line);
			if (prop != null)
				current.push(prop);
		}
	}
	// a card the file ends in the middle of, with no END:VCARD, is read as far as it goes
	if (current != null && current.length > 0)
		result.push({props: plainProps(current)});
	return result;
}

function unescapeText(s) {
	return s.replace(/\\([\\;,nN])/g, (m, c) => c == 'n' || c == 'N' ? '\n' : c);
}

function escapeText(s) {
	return s.replace(/\\/g, '\\\\').replace(/;/g, '\\;').replace(/,/g, '\\,').replace(/\r\n|\r|\n/g, '\\n');
}

function splitStructured(value) {
	let parts = [], current = '';
	for (let i = 0; i < value.length; i++) {
		if (value[i] == '\\' && i + 1 < value.length) { current += value[i] + value[i + 1]; i++; }
		else if (value[i] == ';') { parts.push(unescapeText(current)); current = ''; }
		else current += value[i];
	}
	parts.push(unescapeText(current));
	return parts;
}

function prop(card, name) {
	return card.props.find(p => p.name == name);
}

function props(card, name) {
	return card.props.filter(p => p.name == name);
}

function text(card, name) {
	let p = prop(card, name);
	return p == null ? '' : unescapeText(p.value);
}

function version(card) {
	return text(card, 'VERSION') == '4.0' ? '4.0' : '3.0';
}

function typesOf(p) {
	return p.params.filter(x => x.key == 'TYPE').flatMap(x => x.values).map(v => v.toLowerCase());
}

const TEL_TYPES = [['fax', 'Fax'], ['cell', 'Mobile'], ['work', 'Work'], ['home', 'Home'], ['other', 'Other']];
const TEL_ALIASES = {iphone: 'cell', mobile: 'cell'};
const PLACE_TYPES = [['home', 'Home'], ['work', 'Work'], ['other', 'Other']];

function kindOf(p, choices, aliases) {
	let types = typesOf(p).map(t => (aliases || {})[t] || t);
	for (let [key] of choices) {
		if (types.includes(key))
			return key;
	}
	return 'other';
}

function labelOf(kind, choices) {
	return (choices.find(c => c[0] == kind) || [kind, kind])[1];
}

function displayName(card) {
	let fn = text(card, 'FN').trim();
	if (fn) return fn;
	let n = prop(card, 'N');
	if (n) {
		let c = splitStructured(n.value);
		let composed = [c[3], c[1], c[2], c[0], c[4]].filter(x => x && x.trim()).join(' ');
		if (composed) return composed;
	}
	let org = prop(card, 'ORG');
	if (org && splitStructured(org.value)[0]) return splitStructured(org.value)[0];
	let email = prop(card, 'EMAIL');
	if (email) return email.value;
	let tel = prop(card, 'TEL');
	if (tel) return tel.value;
	return '(No name)';
}

// The list is sorted by last name, as it always has been, or by first name, as the user picks
// and as phones' own contacts offer; this device remembers which.
let sortBy = 'last';
try { if (localStorage.getItem('addressbook.sort') == 'first') sortBy = 'first'; } catch (e) {}

function setSort(by) {
	sortBy = by;
	try { localStorage.setItem('addressbook.sort', by); } catch (e) {}
	renderContacts();
}

// The list shows names as they are written, or last name first, "Smith, Anna", as the user picks
// and as Google's contacts offer; this device remembers which.
let nameOrder = 'first';
try { if (localStorage.getItem('addressbook.names') == 'last') nameOrder = 'last'; } catch (e) {}

function setNameOrder(order) {
	nameOrder = order;
	try { localStorage.setItem('addressbook.names', order); } catch (e) {}
	renderContacts();
}

// last name first only for a name that has both, a last name and a first or middle one
function listName(card) {
	let n = prop(card, 'N');
	if (nameOrder == 'last' && n) {
		let c = splitStructured(n.value).map(x => x.replace(/\s*,\s*/g, ' ').trim());
		let rest = [c[1], c[2]].filter(x => x).join(' ');
		if (c[0] && rest)
			return c[0] + ', ' + rest;
	}
	return displayName(card);
}

// a contact without the name it is sorted by, last or first, is sorted by the other, and one
// with neither by the name it is shown by
function sortKey(card) {
	let n = prop(card, 'N');
	if (n) {
		let c = splitStructured(n.value);
		let family = (c[0] || '').trim(), given = (c[1] || '').trim();
		let key = sortBy == 'first' ? given + ' ' + family : family + ' ' + given;
		if (key.trim()) return key.trim().toLowerCase();
	}
	return displayName(card).toLowerCase();
}

// The letter a contact is listed under, as phones' own contacts group them: an accented letter
// under its plain one where the device's language has them as one letter (É under E, but
// Swedish Ö on its own, after Z), and a name that doesn't start with a letter under #.
const sameLetter = new Intl.Collator(undefined, {sensitivity: 'base'});
function letterOf(key) {
	let first = key ? String.fromCodePoint(key.codePointAt(0)).toLocaleUpperCase() : '';
	if (! /\p{L}/u.test(first))
		return '#';
	// Æ and Œ under A and O where the language has them as two letters
	let plain = {'Æ': 'AE', 'Œ': 'OE'}[first] || first.normalize('NFD')[0];
	return sameLetter.compare(plain, first) == 0 ? plain[0] : first;
}

function photoUrl(card) {
	let p = prop(card, 'PHOTO');
	if (p == null) return null;
	if (p.value.startsWith('data:')) return p.value;
	let encoding = p.params.filter(x => x.key == 'ENCODING').flatMap(x => x.values).map(v => v.toLowerCase());
	if (encoding.includes('b') || encoding.includes('base64')) {
		let type = typesOf(p).find(t => t != 'pref') || 'jpeg';
		return 'data:image/' + (type.includes('/') ? type.split('/')[1] : type) + ';base64,' + p.value.replace(/\s/g, '');
	}
	return null;
}

function formatParams(params) {
	return params.map(x => ';' + x.key + '=' + x.values.map(v => /[:;,]/.test(v) ? '"' + v + '"' : v).join(',')).join('');
}

function line(group, name, params, value) {
	return (group ? group + '.' : '') + name + formatParams(params) + ':' + value;
}

// fold at 75 octets without splitting a UTF-8 sequence
function fold(l) {
	let out = [], current = '', bytes = 0;
	for (let c of l) {
		let code = c.codePointAt(0);
		let size = code < 0x80 ? 1 : code < 0x800 ? 2 : code < 0x10000 ? 3 : 4;
		if (bytes + size > (out.length == 0 ? 75 : 74)) {
			out.push(current);
			current = '';
			bytes = 0;
		}
		current += c;
		bytes += size;
	}
	out.push(current);
	return out.join('\r\n ');
}

function serialise(lines) {
	return ['BEGIN:VCARD'].concat(lines, ['END:VCARD']).map(fold).join('\r\n') + '\r\n';
}

function newUid() {
	return ([1e7]+-1e3+-4e3+-8e3+-1e11).replace(/[018]/g, c =>
		(c ^ crypto.getRandomValues(new Uint8Array(1))[0] & 15 >> c / 4).toString(16));
}

function revision() {
	return new Date().toISOString().replace(/[-:]/g, '').replace(/\.\d+/, '');
}

function toDateInput(value) {
	let m = value.match(/^(\d{4})-?(\d{2})-?(\d{2})/);
	return m ? m[1] + '-' + m[2] + '-' + m[3] : '';
}

// the items of a list property, CATEGORIES or NICKNAME: split on a , that isn't escaped
function listValues(p) {
	return splitUnescaped(p.value, ',').map(v => unescapeText(v).trim()).filter(v => v);
}

// A contact's labels are its CATEGORIES (RFC 6350 6.7.1), which Apple, Google and DAVx5 read
// and write too, on one line or several.
function labelsOf(card) {
	return props(card, 'CATEGORIES').flatMap(listValues).filter((v, i, all) => all.indexOf(v) == i);
}

// ------------------------------------------------------------------ form <-> card

function cardToForm(card) {
	let n = prop(card, 'N');
	let nc = n ? splitStructured(n.value) : [];
	let org = prop(card, 'ORG');
	let bday = prop(card, 'BDAY');
	// A card with only a formatted name - some exporters write no structured one - shows it in
	// the first name, rather than empty name fields that would have it typed in again before
	// it can be saved. Left as it is, its name is saved as it was, apart from the structured one
	// a vCard 3.0 card must have.
	let fn = text(card, 'FN').trim();
	let named = (nc[0] || '').trim() || (nc[1] || '').trim();
	let company = org ? splitStructured(org.value)[0] : '';
	let nick = prop(card, 'NICKNAME');
	return {
		family: nc[0] || '', given: nc[1] || (named || fn == company ? '' : fn),
		prefix: nc[3] || '', suffix: nc[4] || '',
		nick: nick ? listValues(nick).join(', ') : '',
		cats: labelsOf(card),
		org: company,
		title: text(card, 'TITLE'),
		bday: bday ? toDateInput(bday.value) : '',
		bdayRaw: bday ? bday.value : '',
		note: text(card, 'NOTE'),
		tels: props(card, 'TEL').map(p => ({kind: kindOf(p, TEL_TYPES, TEL_ALIASES), value: p.value.replace(/^tel:/i, ''), orig: p})),
		emails: props(card, 'EMAIL').map(p => ({kind: kindOf(p, PLACE_TYPES), value: p.value, orig: p})),
		adrs: props(card, 'ADR').map(p => {
			let c = splitStructured(p.value);
			return {kind: kindOf(p, PLACE_TYPES), street: c[2] || '', city: c[3] || '', region: c[4] || '',
				code: c[5] || '', country: c[6] || '', orig: p};
		}),
		urls: props(card, 'URL').map(p => ({value: p.value, orig: p}))
	};
}

const MANAGED = ['VERSION', 'FN', 'N', 'NICKNAME', 'ORG', 'TITLE', 'TEL', 'EMAIL', 'ADR', 'BDAY', 'URL', 'NOTE', 'CATEGORIES', 'REV'];

// rebuilds a multi-valued property, keeping its group and any parameters we do not manage
function typedLine(entry, name, kind, value, choices, ver, aliases) {
	// a kind left as it was keeps its types as they were: a work mobile whose number is changed
	// stays a work mobile, though the choices only know it as a mobile
	if (entry.orig && kindOf(entry.orig, choices, aliases) == kind)
		return line(entry.orig.group, name, entry.orig.params, value);
	let known = choices.map(c => c[0]).concat(Object.keys(TEL_ALIASES));
	let params = entry.orig ? entry.orig.params.map(x => x.key != 'TYPE' ? x :
			{key: 'TYPE', values: x.values.filter(v => !known.includes(v.toLowerCase()))})
			.filter(x => x.values.length > 0) : [];
	if (kind != 'other')
		params.push({key: 'TYPE', values: [ver == '4.0' ? kind : kind.toUpperCase()]});
	return line(entry.orig ? entry.orig.group : '', name, params, value);
}

// A phone stored as a tel: URI (vCard 4's VALUE=uri) is written back as one, which has no spaces.
function telValue(orig, number) {
	let uri = orig != null && (/^tel:/i.test(orig.value)
		|| orig.params.some(x => x.key == 'VALUE' && x.values.some(v => v.toLowerCase() == 'uri')));
	return uri ? 'tel:' + number.replace(/\s+/g, '-') : number;
}

// A picture kept in the card itself, as phones' own contacts keep one: base64 with its type in
// vCard 3.0 (RFC 2426 3.1.4), a data: URI in vCard 4.0 (RFC 6350 6.2.4)
function photoLine(url, ver) {
	return ver == '4.0' ? 'PHOTO:' + url : 'PHOTO;ENCODING=b;TYPE=JPEG:' + url.slice(url.indexOf(',') + 1);
}

// A picture picked for a contact, as the square in the middle of it, no bigger than 512 pixels a
// side, as a JPEG: the size phones' own contacts keep, turned the way the camera held it
function contactPicture(file) {
	return new Promise((resolve, reject) => {
		let url = URL.createObjectURL(file);
		let img = new Image();
		img.onload = () => {
			URL.revokeObjectURL(url);
			let side = Math.min(img.naturalWidth, img.naturalHeight), size = Math.min(side, 512);
			if (! side)
				return reject(new Error('empty'));
			try {
				let canvas = document.createElement('canvas');
				canvas.width = canvas.height = size;
				// drawn once and read back, so kept in memory rather than on the GPU, as for a thumbnail
				let g = canvas.getContext('2d', {willReadFrequently: true});
				// a JPEG has no transparency: what a PNG leaves clear is white, not black
				g.fillStyle = '#ffffff';
				g.fillRect(0, 0, size, size);
				g.drawImage(img, (img.naturalWidth - side) / 2, (img.naturalHeight - side) / 2, side, side, 0, 0, size, size);
				let picture = canvas.toDataURL('image/jpeg', 0.85);
				// Safari can give an empty one, 'data:,', which would be saved over the photo there is
				if (! picture.startsWith('data:image/jpeg'))
					return reject(new Error('empty'));
				resolve(picture);
			} catch (e) {
				reject(e);
			}
		};
		img.onerror = () => {
			URL.revokeObjectURL(url);
			reject(new Error('unreadable'));
		};
		img.src = url;
	});
}

function formToCard(form, card) {
	let ver = card ? version(card) : '3.0';
	let before = card ? cardToForm(card) : null;
	let lines = ['VERSION:' + ver];
	if (card == null) {
		lines.push('PRODID:-//Peergos//Address Book//EN');
		lines.push('UID:' + newUid());
	}
	// a picture is written only when one was picked or removed
	if (card != null)
		card.props.filter(p => !MANAGED.includes(p.name) && (p.name != 'PHOTO' || form.photo === undefined)).forEach(p => lines.push(p.raw));
	if (form.photo)
		lines.push(photoLine(form.photo, ver));
	// The form shows the first of each of these: any after it, a second note or the name in
	// another language, is kept as it was, after the first, which is the one other apps show.
	let rest = name => {
		if (card != null)
			props(card, name).slice(1).forEach(p => lines.push(p.raw));
	};

	let namesSame = before && before.given == form.given && before.family == form.family
		&& before.prefix == form.prefix && before.suffix == form.suffix;
	let n = card && prop(card, 'N');
	let parts = n ? splitStructured(n.value) : [];
	// a part the form left as it was keeps its own escaping: the additional names are a list,
	// whose commas aren't escaped (RFC 6350 6.2.2)
	let stored = parts.slice(), raw = n ? splitUnescaped(n.value, ';') : [];
	while (parts.length < 5) parts.push('');
	if (namesSame && n) {
		lines.push(n.raw);
	} else if (n || ver == '3.0' || ! namesSame && [form.given, form.family, form.prefix, form.suffix].some(x => x.trim())) {
		parts[0] = form.family; parts[1] = form.given; parts[3] = form.prefix; parts[4] = form.suffix;
		lines.push(line(n ? n.group : '', 'N', n ? n.params : [], parts.map((x, i) => x == stored[i] ? raw[i] : escapeText(x)).join(';')));
	}
	rest('N');
	let fn = card && prop(card, 'FN');
	if (namesSame && fn && fn.value.trim()) {
		lines.push(fn.raw);
	} else {
		// the whole name, with the parts of it the form doesn't show: Dr. John Q. Smith Jr.
		let name = [parts[3], form.given, parts[2], form.family, parts[4]].filter(x => x && x.trim()).join(' ') || form.org
			|| (form.emails[0] || {}).value || (form.tels[0] || {}).value || '';
		lines.push(line(fn ? fn.group : '', 'FN', fn ? fn.params : [], escapeText(name)));
	}
	rest('FN');
	// A changed value keeps its group, which a label another app gave it hangs on, and its
	// parameters, such as its language.
	let single = (name, value, previous, build, keep) => {
		let p = card && prop(card, name);
		if (p && before && value == previous) lines.push(p.raw);
		else if (value.trim()) lines.push(line(p ? p.group : '', name, p ? p.params.filter(keep || (() => true)) : [], build(value)));
		rest(name);
	};
	// the departments after the company name stay with it when only the name is changed
	let units = card && prop(card, 'ORG') ? splitStructured(prop(card, 'ORG').value).slice(1) : [];
	single('ORG', form.org, before && before.org, v => [v].concat(units).map(escapeText).join(';'));
	single('TITLE', form.title, before && before.title, v => escapeText(v));
	// a birthday picked as a date is one now, whatever kind of value it was before
	single('BDAY', form.bday, form.bdayRemoved ? null : before && before.bday, v => ver == '4.0' ? v.replace(/-/g, '') : v, x => x.key != 'VALUE');
	single('NOTE', form.note, before && before.note, v => escapeText(v));
	// several nicknames are one list, split on the commas between them (RFC 6350 6.2.3); one with a
	// comma of its own that is still there stays whole
	let whole = card && prop(card, 'NICKNAME') ? listValues(prop(card, 'NICKNAME')).filter(x => x.includes(',')) : [];
	single('NICKNAME', form.nick, before && before.nick, v => whole.reduce((t, x, i) => t.split(x).join('\u0000' + i + '\u0000'), v)
		.split(',').map(x => x.replace(/\u0000(\d+)\u0000/g, (m, i) => whole[i]).trim()).filter(x => x).map(escapeText).join(','));

	let clean = s => s.replace(/[\r\n]+/g, ' ').trim();
	form.tels.filter(t => clean(t.value)).forEach(t => {
		if (t.orig && t.orig.value.replace(/^tel:/i, '') == t.value && kindOf(t.orig, TEL_TYPES, TEL_ALIASES) == t.kind)
			lines.push(t.orig.raw);
		else
			lines.push(typedLine(t, 'TEL', t.kind, telValue(t.orig, clean(t.value)), TEL_TYPES, ver, TEL_ALIASES));
	});
	form.emails.filter(e => clean(e.value)).forEach(e => {
		if (e.orig && e.orig.value == e.value && kindOf(e.orig, PLACE_TYPES) == e.kind)
			lines.push(e.orig.raw);
		else
			lines.push(typedLine(e, 'EMAIL', e.kind, clean(e.value), PLACE_TYPES, ver));
	});
	form.adrs.filter(a => [a.street, a.city, a.region, a.code, a.country].some(x => x.trim())).forEach(a => {
		let c = a.orig ? splitStructured(a.orig.value) : [];
		while (c.length < 7) c.push('');
		let next = c.slice(0, 2).concat([a.street, a.city, a.region, a.code, a.country]);
		if (a.orig && next.join('\u0000') == c.slice(0, 7).join('\u0000') && kindOf(a.orig, PLACE_TYPES) == a.kind)
			lines.push(a.orig.raw);
		else
			lines.push(typedLine(a, 'ADR', a.kind, next.map(escapeText).join(';'), PLACE_TYPES, ver));
	});
	form.urls.filter(u => clean(u.value)).forEach(u => {
		lines.push(u.orig && u.orig.value == u.value ? u.orig.raw : line(u.orig ? u.orig.group : '', 'URL', u.orig ? u.orig.params : [], clean(u.value)));
	});
	// Labels left as they were keep every line they were on. A label taken off goes from its
	// line, and a new one joins the first line that has one, so a card keeps one line where it
	// had one: not every app reads a second.
	let cats = card ? props(card, 'CATEGORIES') : [];
	if (before && before.cats.join('\n') == form.cats.join('\n')) {
		cats.forEach(p => lines.push(p.raw));
	} else {
		let placed = [];
		let kept = cats.map(p => {
			let values = [];
			for (let v of listValues(p)) {
				if (form.cats.includes(v) && ! placed.includes(v)) {
					values.push(v);
					placed.push(v);
				}
			}
			return values;
		});
		let added = form.cats.filter(v => ! placed.includes(v));
		let target = Math.max(0, kept.findIndex(values => values.length > 0));
		cats.forEach((p, i) => {
			let values = i == target ? kept[i].concat(added) : kept[i];
			if (values.length > 0)
				lines.push(values.join('\n') == listValues(p).join('\n') ? p.raw : line(p.group, 'CATEGORIES', p.params, values.map(escapeText).join(',')));
		});
		if (cats.length == 0 && added.length > 0)
			lines.push(line('', 'CATEGORIES', [], added.map(escapeText).join(',')));
	}
	lines.push('REV:' + revision());
	return serialise(lines);
}

// ------------------------------------------------------------------ host

// Peergos hosts this page on a subdomain of its own and keeps the address books, and asks the
// questions, for it: each request is posted to it and answered under the same id. Only the
// parent, at the address this page's own is a subdomain of, is listened to.
const hostOrigin = location.protocol + '//' + location.host.substring(location.host.indexOf('.') + 1);
const pendingRequests = new Map();
// from a random start, so an answer to the page this one replaced can't pass for one of its own
let nextRequestId = crypto.getRandomValues(new Uint32Array(1))[0];
let started = false;

function host(type, payload) {
	return new Promise((resolve, reject) => {
		let requestId = nextRequestId++;
		pendingRequests.set(requestId, {resolve: resolve, reject: reject});
		window.parent.postMessage(Object.assign({}, payload, {type: type, requestId: requestId}), hostOrigin);
	});
}

window.addEventListener('message', e => {
	if (e.origin !== hostOrigin || e.source !== window.parent || e.data == null || typeof e.data !== 'object')
		return;
	let data = e.data;
	if (data.type == 'ping' || data.type == 'setTheme') {
		applyTheme(data.currentTheme);
		if (data.type == 'ping' && ! started) {
			started = true;
			start();
		}
	} else if (data.type == 'answer') {
		let request = pendingRequests.get(data.requestId);
		if (request == null)
			return;
		pendingRequests.delete(data.requestId);
		if (data.error)
			request.reject(new Error('The request failed'));
		else
			request.resolve(data);
	}
});

async function loadBooks() {
	books = (await host('listBooks')).books;
	books.sort((a, b) => (a.id == DEFAULT_BOOK ? -1 : b.id == DEFAULT_BOOK ? 1 : a.name.localeCompare(b.name)));
}

async function loadCards(book) {
	let list = (await host('loadBook', {book: book})).cards;
	return list.map(c => {
		let parsed = parseCards(c.vcard);
		// text: the card exactly as read, which a save or a delete says it expects to find
		if (parsed.length == 1)
			return {file: c.file, card: parsed[0], text: c.vcard};
		// A file of several contacts, as a copy into the book may leave, isn't edited or moved
		// as its first one, which would lose the rest: each can be made a contact of its own.
		if (parsed.length > 1)
			return {file: c.file, card: {props: [parseLine('FN:' + escapeText(displayName(parsed[0]) + ' and ' + (parsed.length - 1) + ' more'))]},
				cards: parsed, text: c.vcard, several: true};
		// A file that isn't a vCard at all still shows, by its name, so it can be deleted
		// rather than lie there unseen.
		return {file: c.file, card: {props: [parseLine('FN:' + escapeText(c.file))]}, text: c.vcard, unreadable: true};
	});
}

// The same UID always makes the same name, so a contact imported again is found where it was
// put the first time: what a file name shouldn't hold is swapped for a -.
function fileFor(card) {
	let name = text(card, 'UID').replace(/^urn:uuid:/i, '').replace(/[^A-Za-z0-9_\-@.]/g, '-').substring(0, 200);
	return (name && !name.startsWith('.') ? name : newUid()) + '.vcf';
}

// whether two texts are the same card, written the way this app writes it: one the Custom Apps
// version stored as the quoted-printable it was imported as is the same as it read now
function sameCard(a, b) {
	if (a == null || b == null || a === b)
		return a === b;
	let written = t => {
		let parsed = parseCards(t);
		return parsed.length == 1 ? serialise(parsed[0].props.map(p => p.raw)) : t;
	};
	return written(a) === written(b);
}

// ------------------------------------------------------------------ actions

async function openBook(id) {
	if (unsavedForm() && ! await discard())
		return;
	closeMenu(false);
	let token = ++loadToken;
	paneVersion++;
	currentBook = id;
	currentLabel = null;
	selectedFile = null;
	cards = [];
	loading = true;
	loadFailed = false;
	try { localStorage.setItem('addressbook.book', id); } catch (e) {}
	renderBooks();
	renderContacts();
	renderDetail();
	let loaded = [], failed = false;
	try {
		loaded = await loadCards(id);
	} catch (e) {
		failed = true;
	}
	// opened again since, this book or another: the later opening's contacts are the ones shown
	if (token != loadToken)
		return;
	cards = loaded;
	loading = false;
	loadFailed = failed;
	renderBooks();
	renderContacts();
}

// the book read again, with a contact open in it if it is still there
async function reopen(book, file) {
	await openBook(book);
	if (currentBook == book && file != null && cards.some(c => c.file == file)) {
		selectedFile = file;
		renderContacts();
		renderDetail();
	}
}

// The book read again once an action is done: as reopen while the pane still shows what the
// action started from, and otherwise only its list, leaving what the user opened since.
async function reload(book, file, pane) {
	if (currentBook != book)
		return;
	if (paneVersion == pane) {
		await reopen(book, file);
		return;
	}
	let token = ++loadToken;
	let loaded = null;
	relisting++;
	try {
		loaded = await loadCards(book);
	} catch (e) {
	} finally {
		relisting--;
	}
	if (token != loadToken)
		return;
	loading = false;
	loadFailed = loaded == null;
	cards = loaded || [];
	renderBooks();
	renderContacts();
}

async function newBook() {
	try {
		let answer = await host('newBook');
		if (answer.cancelled) return;
		await loadBooks();
		// listed even when a form with changes in it keeps it from opening
		renderBooks();
		openBook(answer.book);
	} catch (e) {
		status('Could not create the address book');
	}
}

async function renameBook() {
	let book = books.find(b => b.id == currentBook);
	try {
		let answer = await host('renameBook', {book: currentBook, name: book ? book.name : ''});
		if (answer.cancelled) return;
		await loadBooks();
		renderBooks();
	} catch (e) {
		status('Could not rename the address book');
	}
}

async function deleteBook() {
	if (currentBook == DEFAULT_BOOK) return;
	let book = books.find(b => b.id == currentBook);
	try {
		let answer = await host('deleteBook', {book: currentBook, name: book ? book.name : currentBook});
		if (answer.cancelled) return;
		await loadBooks();
		// a form open in it went with it: there is nothing left to ask about
		editing = null;
		openBook(DEFAULT_BOOK);
	} catch (e) {
		status('Could not delete the address book');
	}
}

// The form on screen, while it is: leaving it with changes in it asks first, as phones' own
// contacts do. A form being saved, or one nothing was changed in, is left straight away.
let editing = null;

function unsavedForm() {
	return editing != null && editing.changed();
}

async function discard() {
	let asked = editing;
	try {
		return (await host('discardChanges')).discard === true && editing === asked;
	} catch (e) {
		return false;
	}
}

async function newContact() {
	if (unsavedForm() && ! await discard())
		return;
	paneVersion++;
	selectedFile = null;
	renderContacts();
	renderForm(null);
}

async function selectContact(file) {
	if (unsavedForm() && ! await discard())
		return;
	paneVersion++;
	selectedFile = file;
	renderContacts();
	renderDetail();
}

// Work that waits on Peergos is done in the book it started in. Another book may be open by the
// time it finishes, and that book's list is left alone.
async function saveContact(form, entry, picking) {
	let book = currentBook;
	let pane = paneVersion;
	// a photo still being read is in what is saved, and one that couldn't be is said to be left out
	let saved = await picking === false ? "Saved, without the new picture: it couldn't be read" : 'Saved';
	let vcard = formToCard(form, entry ? entry.card : null);
	let file = entry ? entry.file : fileFor(parseCards(vcard)[0]);
	let answer;
	try {
		// Peergos asks before saving over a change made elsewhere since this was read
		answer = await host('saveCard', {book: book, file: file, vcard: vcard, expected: entry ? entry.text : null,
			ask: true, name: displayName(parseCards(vcard)[0])});
	} catch (e) {
		status('Could not save the contact');
		return;
	}
	if (answer.conflict) {
		status('Not saved. It had changed elsewhere, so it now shows that change');
		await reload(book, answer.current != null ? file : null, pane);
		return;
	}
	if (currentBook != book) {
		status(saved);
		return;
	}
	// the book is being read again, maybe from before this was saved: read once more after it
	if (loading || relisting) {
		status(saved);
		await reload(book, file, pane);
		return;
	}
	let updated = {file: file, card: parseCards(vcard)[0], text: vcard};
	cards = cards.filter(c => c.file != file).concat([updated]);
	if (paneVersion == pane) {
		selectedFile = file;
		renderDetail();
	}
	renderBooks();
	renderContacts();
	status(saved);
}

async function deleteContact(entry) {
	let book = currentBook;
	let pane = paneVersion;
	try {
		let answer = await host('deleteCard', {book: book, file: entry.file, name: displayName(entry.card), expected: entry.text});
		if (answer.cancelled) return;
		if (answer.conflict) {
			status('Not deleted. It had changed elsewhere, so it now shows that change');
			await reload(book, entry.file, pane);
			return;
		}
	} catch (e) {
		status('Could not delete the contact');
		return;
	}
	if (currentBook != book)
		return;
	if (loading || relisting)
		await reload(book, null, pane);
	else
		cards = cards.filter(c => c.file != entry.file);
	if (paneVersion == pane) {
		selectedFile = null;
		renderDetail();
	}
	renderBooks();
	renderContacts();
	// as phones' own contacts do, a delete can be undone for a while; one that couldn't be read, or
	// not all as text (UTF-8), or that Peergos wouldn't save as it is, can't be written back as it was
	if (! entry.unreadable && /^BEGIN:VCARD/i.test(entry.text.trim()) && ! entry.text.includes('\uFFFD'))
		status('Deleted ' + displayName(entry.card), false, {label: 'Undo', run: () => restoreContact(book, entry, pane)});
}

// The file written back as it was stored, unless another has been saved under its name since. It
// is opened again where nothing else has been opened since the delete.
async function restoreContact(book, entry, pane) {
	try {
		let answer = await host('saveCard', {book: book, file: entry.file, vcard: entry.text, expected: null});
		if (answer.conflict) {
			status('Not restored. Another contact has been saved in its place');
			return;
		}
	} catch (e) {
		status('Could not restore the contact');
		return;
	}
	// back in the list as it was, rather than the book read again, which empties the list, drops
	// the label it is filtered by and scrolls it to the top
	if (currentBook == book && ! loading && ! relisting && ! cards.some(c => c.file == entry.file)) {
		cards.push(entry);
		if (paneVersion == pane) {
			selectedFile = entry.file;
			renderDetail();
		}
		renderBooks();
		renderContacts();
	} else
		await reload(book, entry.file, pane);
	// the Undo button had the focus, and is gone: the contact's row has it, where it is on screen
	let row = document.querySelector('#contacts .list-row[aria-current="true"]');
	if (selectedFile == entry.file && document.hasFocus() && document.activeElement == document.body && row && row.offsetParent)
		row.focus();
	status('Restored ' + displayName(entry.card));
}

// Puts a card in a book without replacing one there under the same name: the same card is left
// as it is, and a different one keeps its place while this one gets a UID, and a file, of its
// own. Says where the card went, and whether it was 'added', already 'there', or put 'beside'.
async function addCard(book, card) {
	let vcard = serialise(card.props.map(p => p.raw));
	let file = fileFor(card);
	// one with its UID under another name - as a CardDAV client names its own - is found too,
	// in the book that is open
	let uid = text(card, 'UID');
	let twin = uid && currentBook == book && ! loading
		? cards.find(c => ! c.unreadable && ! c.several && c.file != file && text(c.card, 'UID') == uid) : null;
	if (twin != null) {
		if (sameCard(twin.text, vcard))
			return {file: twin.file, card: twin.card, text: twin.text, how: 'there'};
	} else {
		let answer = await host('saveCard', {book: book, file: file, vcard: vcard, expected: null});
		if (! answer.conflict)
			return {file: file, card: card, text: vcard, how: 'added'};
		if (sameCard(answer.current, vcard))
			return {file: file, card: card, text: answer.current, how: 'there'};
	}
	card.props = card.props.filter(p => p.name != 'UID').concat([parseLine('UID:' + newUid())]);
	vcard = serialise(card.props.map(p => p.raw));
	file = fileFor(card);
	if ((await host('saveCard', {book: book, file: file, vcard: vcard, expected: null})).conflict)
		throw new Error('No room for ' + file);
	return {file: file, card: card, text: vcard, how: 'beside'};
}

async function moveContact(entry, target) {
	let from = currentBook;
	let pane = paneVersion;
	let vcard = serialise(entry.card.props.map(p => p.raw));
	let moved, placed;
	try {
		// written before it is removed, so a failure part way leaves a copy rather than nothing
		placed = await addCard(target, parseCards(vcard)[0]);
		moved = await host('deleteCard', {book: from, file: entry.file, expected: entry.text});
	} catch (e) {
		status(placed ? 'Copied to the other book, but could not be removed from this one' : 'Could not move the contact');
		if (paneVersion == pane)
			renderDetail();
		return;
	}
	let book = books.find(b => b.id == target);
	if (moved.conflict) {
		// both are kept: the copy as it was read, and the original with the change made to it
		status('Copied to ' + (book ? book.name : target) + '. The original had changed elsewhere, so it was kept too');
		await reload(from, null, pane);
		return;
	}
	status('Moved to ' + (book ? book.name : target) + (placed.how == 'beside' ? ', beside a different version of it there' : ''));
	if (currentBook == from && (loading || relisting)) {
		await reload(from, null, pane);
	} else if (currentBook == from) {
		cards = cards.filter(c => c.file != entry.file);
		if (paneVersion == pane) {
			selectedFile = null;
			renderDetail();
		}
		renderBooks();
		renderContacts();
	} else if (currentBook == target) {
		// opened while the contact was on its way, so it may have been read without it: the list
		// read again, leaving a form open in the meantime as it is
		reload(target, null, null);
	}
}

// Makes each contact in a file of several a contact of its own, as an import would, and then
// deletes the file - unless it changed meanwhile, when it stays too.
async function splitFile(entry) {
	let book = currentBook;
	let pane = paneVersion;
	let failed = 0;
	status('Making each a contact', true);
	for (let card of entry.cards) {
		if (!prop(card, 'UID'))
			card.props.push(parseLine('UID:' + newUid()));
		try {
			await addCard(book, card);
		} catch (e) {
			failed++;
		}
	}
	if (failed > 0) {
		status(failed + ' of them could not be made contacts, so the file stays');
	} else {
		try {
			let answer = await host('deleteCard', {book: book, file: entry.file, expected: entry.text});
			status(answer.conflict ? 'Each is a contact now. The file had changed elsewhere, so it stays too' : 'Each is a contact of its own now');
		} catch (e) {
			status('Each is a contact now, but the file could not be deleted');
		}
	}
	await reload(book, null, pane);
}

function importCount() {
	return {found: 0, added: 0, there: 0, beside: 0, failed: 0, missed: false};
}

// Adds the cards in a file's text to a book, counting how each went: an import adds and never
// replaces - a contact imported again is already there, and one changed since is kept beside
// the imported version rather than lost to it.
async function importCards(textContent, book, count) {
	let parsed = parseCards(textContent);
	count.found += parsed.length;
	for (let i = 0; i < parsed.length; i++) {
		let card = parsed[i];
		if (!prop(card, 'UID'))
			card.props.push(parseLine('UID:' + newUid()));
		if (!prop(card, 'VERSION'))
			card.props.unshift(parseLine('VERSION:3.0'));
		status('Importing ' + (i + 1) + ' of ' + parsed.length, true);
		try {
			let placed = await addCard(book, card);
			count[placed.how]++;
			if (currentBook == book && (loading || relisting))
				count.missed = true;
			else if (currentBook == book && placed.how != 'there')
				cards = cards.filter(c => c.file != placed.file).concat([{file: placed.file, card: placed.card, text: placed.text}]);
		} catch (e) {
			count.failed++;
		}
	}
}

function finishImport(book, count) {
	if (count.found == 0) {
		status('No contacts found in that file');
		return;
	}
	if (currentBook == book) {
		// read again while the import went on: once more, now that it is in
		if (loading || relisting || count.missed) {
			reload(book, null, null);
		} else {
			renderBooks();
			renderContacts();
		}
	}
	status('Imported ' + (count.added + count.beside)
		+ (count.there > 0 ? ', ' + count.there + ' already here' : '')
		+ (count.beside > 0 ? ', ' + count.beside + ' kept beside a different version' : '')
		+ (count.failed > 0 ? ', ' + count.failed + ' failed' : ''));
}

async function importText(textContent) {
	let book = currentBook;
	let count = importCount();
	await importCards(textContent, book, count);
	finishImport(book, count);
}

// read as FileReader reads it, which every browser this runs in has: Blob's text() is newer
// than Safari 13
function readText(file) {
	return new Promise((resolve, reject) => {
		let reader = new FileReader();
		reader.onload = () => resolve(reader.result);
		reader.onerror = () => reject(reader.error);
		reader.readAsText(file);
	});
}

// every file of one import goes to the book it was started in, and is counted in one summary
async function importFiles(input) {
	let book = currentBook;
	let count = importCount();
	try {
		for (let f of Array.from(input.files)) {
			try {
				await importCards(await readText(f), book, count);
			} catch (e) {
				// a file that can't be read is one that failed
				count.found++;
				count.failed++;
			}
		}
	} finally {
		input.value = '';
	}
	finishImport(book, count);
}

// ------------------------------------------------------------------ rendering

// line icons drawn in the text's colour, in the style of the Peergos sprite
const ICONS = {
	plus: '<path d="M12 5v14M5 12h14"/>',
	more: '<path d="M12 5h.01M12 12h.01M12 19h.01" stroke-width="3"/>',
	back: '<path d="M15 6l-6 6 6 6"/>',
	close: '<path d="M6 6l12 12M18 6 6 18"/>',
	chevron: '<path d="m6 9 6 6 6-6"/>',
	search: '<circle cx="11" cy="11" r="6"/><path d="m20 20-4.2-4.2"/>',
	phone: '<path d="M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2z"/>',
	mail: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="m3.5 6.5 8.5 7 8.5-7"/>',
	globe: '<circle cx="12" cy="12" r="8.5"/><path d="M3.5 12h17M12 3.5c2.5 2.6 3.5 5.4 3.5 8.5S14.5 17.9 12 20.5M12 3.5C9.5 6.1 8.5 8.9 8.5 12s1 5.9 3.5 8.5"/>',
	pin: '<path d="M12 21s-6.5-6.2-6.5-11a6.5 6.5 0 0 1 13 0c0 4.8-6.5 11-6.5 11z"/><circle cx="12" cy="10" r="2.3"/>',
	cake: '<path d="M4 20h16v-6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2z"/><path d="M4 16c2 1.2 4 1.2 5.3 0 1.4 1.2 4 1.2 5.4 0 1.3 1.2 3.3 1.2 5.3 0M12 12V8M12 5.5v.01"/>',
	person: '<circle cx="12" cy="8.5" r="3.8"/><path d="M4.5 20a7.5 7.5 0 0 1 15 0"/>',
	tag: '<path d="M3.5 12.5V5a1.5 1.5 0 0 1 1.5-1.5h7.5l8 8a1.5 1.5 0 0 1 0 2.1l-6.4 6.4a1.5 1.5 0 0 1-2.1 0z"/><circle cx="8" cy="8" r="1.3"/>',
	text: '<path d="M5 6h14M5 10h14M5 14h10M5 18h7"/>',
	copy: '<rect x="8" y="8" width="12" height="12" rx="2"/><path d="M16 8V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h2"/>',
	download: '<path d="M12 4v11M7.5 10.5 12 15l4.5-4.5M5 19h14"/>',
	upload: '<path d="M12 15V4M7.5 8.5 12 4l4.5 4.5M5 19h14"/>',
	book: '<path d="M5 4.5A1.5 1.5 0 0 1 6.5 3H19v15H6.5A1.5 1.5 0 0 0 5 19.5z"/><path d="M5 19.5A1.5 1.5 0 0 0 6.5 21H19v-3"/><path d="M9 7.5h6"/>',
	edit: '<path d="M4 20h4L19 9l-4-4L4 16z"/><path d="m13.5 6.5 4 4"/>',
	check: '<path d="m5 12.5 4.5 4.5L19 7.5"/>',
	camera: '<path d="M4 8.5A1.5 1.5 0 0 1 5.5 7h2.3l1.5-2h5.4l1.5 2h2.3A1.5 1.5 0 0 1 20 8.5v9a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 17.5z"/><circle cx="12" cy="12.5" r="3.5"/>',
	trash: '<path d="M4 7h16M9 7V4.5h6V7M6.5 7l1 12.5h9L17.5 7M10 11v5M14 11v5"/>'
};

function icon(name) {
	let svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
	svg.setAttribute('viewBox', '0 0 24 24');
	svg.setAttribute('aria-hidden', 'true');
	svg.setAttribute('class', 'icon');
	// the markup is this file's own, above
	svg.innerHTML = ICONS[name] || '';
	return svg;
}

function el(tag, attrs, children) {
	let e = document.createElement(tag);
	for (let [k, v] of Object.entries(attrs || {})) {
		if (k == 'text') e.textContent = v;
		else if (k.startsWith('on')) e[k] = v;
		else e.setAttribute(k, v);
	}
	(children || []).forEach(c => c && e.appendChild(c));
	return e;
}

// a button with an icon before its words
function button(label, iconName, attrs) {
	return el('button', Object.assign({type: 'button'}, attrs), [iconName ? icon(iconName) : null, el('span', {text: label})]);
}

// a button that is only an icon, named for a screen reader and for the pointer
function iconButton(iconName, label, onclick, cls) {
	return el('button', {type: 'button', class: 'icon-button' + (cls ? ' ' + cls : ''), 'aria-label': label, title: label, onclick: onclick}, [icon(iconName)]);
}

function menuButton(label, onclick, cls) {
	let b = iconButton('more', label, onclick, cls);
	b.setAttribute('aria-haspopup', 'menu');
	b.setAttribute('aria-expanded', 'false');
	return b;
}

function avatar(card, big) {
	let url = photoUrl(card);
	if (url)
		return el('img', {class: 'avatar' + (big ? ' big' : ''), src: url, alt: ''});
	let name = displayName(card);
	let initials = name.split(/\s+/).filter(x => x).slice(0, 2).map(x => x[0].toUpperCase()).join('');
	let hash = 0;
	for (let c of name) hash = (hash * 31 + c.charCodeAt(0)) | 0;
	// the initials are only a picture of the name beside them, which is what is read out
	return el('div', {class: 'avatar' + (big ? ' big' : ''), text: initials || '?', 'aria-hidden': 'true',
		style: 'background: hsl(' + (Math.abs(hash) % 360) + ', 45%, 50%)'});
}

// Each row is a button, so a book or a contact can be reached with Tab and opened with Enter or
// Space. A list is drawn again whenever anything in it changes, which would drop the focus a
// keyboard user had in it, so it goes to the open row instead.
function row(open, onclick, children) {
	return el('button', {type: 'button', class: 'list-row', 'aria-current': open ? 'true' : 'false', onclick: onclick}, children);
}

function keepFocus(list, draw) {
	let hadFocus = list.contains(document.activeElement);
	draw();
	// with none open, the first row, so the place stays in the list rather than going to the page
	let row = list.querySelector('.list-row[aria-current="true"]') || list.querySelector('.list-row');
	if (hadFocus && row)
		row.focus();
}

// the labels of the open book's contacts, each with how many have it
function labelCounts() {
	let counts = new Map();
	if (! loading && ! loadFailed)
		cards.filter(c => ! c.unreadable && ! c.several).forEach(c => labelsOf(c.card).forEach(l => counts.set(l, (counts.get(l) || 0) + 1)));
	return Array.from(counts.entries()).sort((a, b) => a[0].localeCompare(b[0]));
}

// the contacts the list is of: the open book's, or those of it with the picked label
function inView(entry) {
	return currentLabel == null || (! entry.unreadable && ! entry.several && labelsOf(entry.card).includes(currentLabel));
}

function pickLabel(label) {
	currentLabel = label;
	renderBooks();
	renderContacts();
}

function renderBooks() {
	let labels = labelCounts();
	// a label no contact has any more, after an edit or a delete, is no longer a place to be
	if (currentLabel != null && ! labels.some(l => l[0] == currentLabel))
		currentLabel = null;
	let list = document.getElementById('bookList');
	keepFocus(list, () => {
		list.innerHTML = '';
		books.forEach(b => {
			let open = b.id == currentBook;
			list.appendChild(el('li', {}, [
				row(open, () => open && currentLabel != null ? pickLabel(null) : openBook(b.id), [
					icon('book'),
					el('span', {class: 'name', text: b.name}),
					open && ! loadFailed && ! loading ? el('span', {class: 'count', text: String(cards.length)}) : null
				]),
				open ? menuButton('Sort, export, rename or delete ' + b.name, e => bookMenu(e.currentTarget, false), 'row-menu') : null
			]));
		});
	});
	let labelList = document.getElementById('labelList');
	document.getElementById('labelsHead').hidden = labels.length == 0;
	keepFocus(labelList, () => {
		labelList.innerHTML = '';
		labels.forEach(([label, count]) => labelList.appendChild(el('li', {}, [
			row(label == currentLabel, () => pickLabel(label == currentLabel ? null : label), [
				icon('tag'), el('span', {class: 'name', text: label}), el('span', {class: 'count', text: String(count)})
			])
		])));
	});
	let book = books.find(b => b.id == currentBook);
	let title = currentLabel != null ? currentLabel : book ? book.name : '';
	document.getElementById('bookTitle').textContent = title;
	document.getElementById('bookSwitchName').textContent = title;
	document.getElementById('bookCount').textContent = loading || loadFailed ? '' : String(cards.filter(inView).length);
}

function entryMatches(entry, query) {
	return entry.several ? entry.cards.some(card => matches(card, query)) : matches(entry.card, query);
}

// Searched as phones' own contacts are: every part of a contact a person reads, not its photo or
// the ids apps keep; a letter with or without its accent; a number with or without its spaces.
const UNSEARCHED = ['VERSION', 'UID', 'REV', 'PRODID', 'KIND', 'PHOTO', 'LOGO', 'SOUND', 'KEY'];

// letters typed without their accents, strokes or ligatures still find them: Lodz finds Łódź,
// strasse Straße, and full-width letters their plain ones
function searchable(s) {
	return s.normalize('NFKD').replace(/[\u0300-\u036f]/g, '').toLowerCase()
		.replace(/[łøđħŧıßæœ]/g, c => ({ł: 'l', ø: 'o', đ: 'd', ħ: 'h', ŧ: 't', ı: 'i', ß: 'ss', æ: 'ae', œ: 'oe'})[c]);
}

function matches(card, query) {
	if (!query) return true;
	let digits = query.replace(/\D/g, '');
	if (digits.length >= 3 && /^[\d\s()+.\/-]+$/.test(query) && props(card, 'TEL').some(p => p.value.replace(/\D/g, '').includes(digits)))
		return true;
	// not another app's own X- properties, ids and labels, other than a name's spoken form
	let haystack = searchable([displayName(card)].concat(card.props.filter(p => ! UNSEARCHED.includes(p.name)
		&& (! p.name.startsWith('X-') || p.name.startsWith('X-PHONETIC'))).map(p => unescapeText(p.value))).join(' '));
	return searchable(query).split(/[\s,]+/).every(q => haystack.includes(q));
}

function renderContacts() {
	let list = document.getElementById('contacts');
	keepFocus(list, () => drawContacts(list));
}

function drawContacts(list) {
	list.innerHTML = '';
	let letters = [];
	try {
		if (loading) {
			list.appendChild(el('li', {class: 'empty', text: 'Loading…'}));
			return;
		}
		if (loadFailed) {
			list.appendChild(el('li', {class: 'empty'}, [
				el('p', {text: "Couldn't load this address book."}),
				el('button', {type: 'button', text: 'Try again', onclick: () => openBook(currentBook)})
			]));
			return;
		}
		let query = document.getElementById('search').value.trim();
		// a file of several contacts by its first; those under # after every letter
		let order = new Map(cards.map(c => {
			let key = sortKey(c.several ? c.cards[0] : c.card);
			return [c, {key: key, letter: letterOf(key)}];
		}));
		let shown = cards.filter(c => inView(c) && entryMatches(c, query)).sort((a, b) => {
			let x = order.get(a), y = order.get(b);
			return (x.letter == '#') - (y.letter == '#') || x.key.localeCompare(y.key);
		});
		if (shown.length == 0) {
			list.appendChild(el('li', {class: 'empty', text: cards.length == 0 ? 'No contacts yet' : 'No matches'}));
			return;
		}
		let letter = null;
		shown.forEach(c => {
			let first = order.get(c).letter;
			// one heading for the letters the sort has as one, such as a hiragana and its katakana
			if (letter == null || sameLetter.compare(first, letter) != 0) {
				letter = first;
				letters.push({letter: letter, heading: list.appendChild(el('li', {class: 'letter', text: letter}))});
			}
			let sub = c.unreadable ? "Can't be read" : c.several ? c.cards.length + ' contacts in one file' : text(c.card, 'ORG') ? splitStructured(prop(c.card, 'ORG').value)[0]
				: (prop(c.card, 'EMAIL') || prop(c.card, 'TEL') || {value: ''}).value;
			// one with only an email address or a number has it for a name, and needs it only once
			let name = listName(c.card);
			list.appendChild(el('li', {class: 'card'}, [
				row(c.file == selectedFile, () => selectContact(c.file), [
					avatar(c.card, false),
					el('div', {class: 'names'}, [el('div', {text: name}), sub && sub != name ? el('div', {class: 'sub', text: sub}) : null])
				])
			]));
		});
	} finally {
		drawIndex(list, letters);
	}
}

// On a phone, the letters down the list's edge: a finger on one, or sliding over them, brings
// its contacts to the top. The letters are those the list has, in any script. It is a shortcut
// only: every contact is reached by scrolling, or found by searching, as well.
function drawIndex(list, letters) {
	let index = document.getElementById('azIndex');
	index.innerHTML = '';
	letters.forEach(l => index.appendChild(el('span', {text: l.letter})));
	fitIndex();
	// beside the list's scroll bar, where it has one that takes room
	index.style.right = (list.offsetWidth - list.clientWidth) + 'px';
	index.onpointerdown = e => {
		index.setPointerCapture(e.pointerId);
		jump(e);
	};
	index.onpointermove = e => {
		if (index.hasPointerCapture(e.pointerId))
			jump(e);
	};
	let jump = e => {
		let spans = Array.from(index.children);
		let i = spans.findIndex(s => e.clientY < s.getBoundingClientRect().bottom);
		let target = letters[i < 0 ? letters.length - 1 : i];
		// to the first contact under the letter, less the letter's height: the letter itself is
		// sticky, and says where it is stuck rather than where it starts
		if (target)
			list.scrollTop = target.heading.nextSibling.offsetTop - target.heading.offsetHeight;
	};
}

// left out where its letters don't all fit, as above the keyboard
function fitIndex() {
	let index = document.getElementById('azIndex');
	index.hidden = index.children.length < 2;
	if (! index.hidden && index.scrollHeight > index.clientHeight)
		index.hidden = true;
}

function showDetailPane(show) {
	document.getElementById('app').classList.toggle('show-detail', show);
	fitIndex();
}

function closeDetail() {
	paneVersion++;
	selectedFile = null;
	renderContacts();
	renderDetail();
}

// on a phone, where the contact takes the whole screen, the way back to the list
function backButton() {
	return iconButton('back', 'Back', closeDetail, 'back');
}

// the bar along the top of a contact: back on a phone, and what can be done to it
function detailBar(actions) {
	return el('div', {class: 'detail-bar'}, [backButton(), el('span', {class: 'spacer'})].concat(actions));
}

function renderDetail() {
	editing = null;
	// a menu of what is about to be drawn again would act on what it no longer shows
	if (menu != null && document.getElementById('detail').contains(menu.anchor))
		closeMenu(false);
	let pane = document.getElementById('detail');
	pane.innerHTML = '';
	let entry = cards.find(c => c.file == selectedFile);
	if (entry == null) {
		showDetailPane(false);
		pane.appendChild(el('div', {class: 'empty', text: cards.length > 0 ? 'Select a contact' : ''}));
		return;
	}
	showDetailPane(true);
	if (entry.unreadable) {
		pane.appendChild(detailBar([]));
		pane.appendChild(el('div', {class: 'detail'}, [
			el('h1', {text: entry.file}),
			el('p', {text: "This file can't be read as a contact. Here is how it starts:"}),
			el('pre', {class: 'unreadable', text: entry.text.substring(0, 400)}),
			el('div', {class: 'actions'}, [button('Delete', 'trash', {class: 'danger', onclick: () => deleteContact(entry)})])
		]));
		return;
	}
	if (entry.several) {
		pane.appendChild(detailBar([]));
		pane.appendChild(el('div', {class: 'detail'}, [
			el('h1', {text: entry.file}),
			el('p', {text: 'This file holds ' + entry.cards.length + ' contacts. To edit or move one, first make each a contact of its own:'}),
			el('ul', {class: 'several'}, entry.cards.map(card => el('li', {text: displayName(card)}))),
			el('div', {class: 'actions'}, [
				el('button', {type: 'button', class: 'primary', text: 'Make each a contact', onclick: () => splitFile(entry)}),
				button('Delete', 'trash', {class: 'danger', onclick: () => deleteContact(entry)})
			])
		]));
		return;
	}
	let card = entry.card;
	let form = cardToForm(card);
	let name = displayName(card);
	let sub = [form.title, form.org != name ? form.org : ''].filter(x => x.trim()).join(' · ');
	pane.appendChild(detailBar([
		button('Edit', 'edit', {class: 'primary', onclick: () => { paneVersion++; renderForm(entry); }}),
		menuButton('Export, move or delete', e => contactMenu(e.currentTarget, entry))
	]));
	pane.appendChild(el('div', {class: 'detail'}, [
		el('div', {class: 'detail-head'}, [
			avatar(card, true),
			el('div', {class: 'names'}, [el('h1', {text: name}), sub ? el('div', {class: 'sub', text: sub}) : null])
		]),
		quickActions(form, entry),
		el('div', {class: 'fields'}, fieldRows(form))
	]));
}

// Call, Email and the website, as under a name in a phone's own contacts: each opens the first
// of its kind, and one the contact has none of is there, unavailable, so they don't move about.
function quickActions(form, entry) {
	let tel = form.tels.find(t => /\d/.test(dialString(t.value)));
	let mail = form.emails.find(m => m.value.trim());
	let site = form.urls.find(u => webAddress(u.value));
	let quick = (iconName, label, available, onclick, title) => {
		let b = el('button', {type: 'button', class: 'quick', title: title || label, onclick: onclick}, [icon(iconName), el('span', {text: label})]);
		b.disabled = ! available;
		return b;
	};
	return el('div', {class: 'quick-actions'}, [
		quick('phone', 'Call', tel, () => openOutside('tel', dialString(tel.value))),
		quick('mail', 'Email', mail, () => openOutside('mailto', mail.value)),
		site ? quick('globe', 'Website', true, () => openOutside('web', webAddress(site.value))) : null,
		quick('copy', 'Copy', true, () => copyContact(entry), 'Copy contact as text')
	]);
}

// a birthday in words, in the device's language: with its year if it has one
function birthdayText(form) {
	let m = form.bdayRaw.match(/^(?:(\d{4})|--)-?(\d{2})-?(\d{2})/);
	if (m == null)
		return form.bdayRaw;
	// a year before 100 set on its own, as the constructor would read it as 19xx
	let date = new Date(2000, Number(m[2]) - 1, Number(m[3]));
	if (date.getMonth() != Number(m[2]) - 1)
		return form.bdayRaw;
	if (m[1]) {
		date.setFullYear(Number(m[1]));
		// 29 February only in a year that has one
		if (date.getMonth() != Number(m[2]) - 1)
			return form.bdayRaw;
	}
	return date.toLocaleDateString(undefined, m[1] ? {day: 'numeric', month: 'long', year: 'numeric'} : {day: 'numeric', month: 'long'});
}

function addressLines(a) {
	return [a.street, [a.code, a.city].filter(x => x.trim()).join(' ') + (a.region.trim() ? ', ' + a.region : ''), a.country]
		.map(x => x.trim()).filter(x => x);
}

// a contact's details, an icon to each kind, and under each value what it is
function fieldRows(form) {
	let rows = [];
	let add = (iconName, label, value, copy, copyLabel) => rows.push(el('div', {class: 'field-row'}, [
		el('span', {class: 'field-icon'}, [iconName ? icon(iconName) : null]),
		el('div', {class: 'field-text'}, [value, el('div', {class: 'field-label', text: label})]),
		copy != null ? iconButton('copy', copyLabel, () => copyValue(copy), 'copy') : null
	]));
	form.tels.filter(t => t.value.trim()).forEach((t, i) => {
		let kind = labelOf(t.kind, TEL_TYPES);
		add(i == 0 ? 'phone' : null, kind, /\d/.test(dialString(t.value)) ? outsideLink('tel', t.value) : el('div', {text: t.value}), t.value, 'Copy ' + kind.toLowerCase() + ' number');
	});
	form.emails.filter(m => m.value.trim()).forEach((m, i) => {
		let kind = labelOf(m.kind, PLACE_TYPES);
		add(i == 0 ? 'mail' : null, kind, outsideLink('mailto', m.value), m.value, 'Copy ' + kind.toLowerCase() + ' email');
	});
	form.adrs.map(a => ({kind: labelOf(a.kind, PLACE_TYPES), lines: addressLines(a).join('\n')})).filter(a => a.lines).forEach((a, i) =>
		add(i == 0 ? 'pin' : null, a.kind, el('div', {class: 'lines', text: a.lines}), a.lines, 'Copy ' + a.kind.toLowerCase() + ' address'));
	form.urls.filter(u => u.value.trim()).forEach(u =>
		add('globe', 'Website', webAddress(u.value) ? outsideLink('web', u.value) : el('div', {text: u.value}), u.value, 'Copy website'));
	if (form.bdayRaw.trim())
		add('cake', 'Birthday', el('div', {text: birthdayText(form)}));
	if (form.nick)
		add('person', 'Nickname', el('div', {text: form.nick}));
	if (form.cats.length > 0)
		add('tag', 'Labels', el('div', {class: 'chips'}, form.cats.map(c => el('span', {class: 'chip', text: c}))));
	if (form.note.trim())
		add('text', 'Note', el('div', {class: 'lines', text: form.note}));
	return rows;
}

// an address on the web, which is all a website is opened as; Apple's contacts write its : as \:
function webAddress(value) {
	try {
		let url = new URL(value.trim().replace(/\\:/g, ':'));
		return url.protocol == 'http:' || url.protocol == 'https:' ? url.href : null;
	} catch (e) {
		return null;
	}
}

// A number, an email address or a website, as a link. This frame may open neither another app
// nor a window, so Peergos opens it, from the value itself: the link's address is there for
// what a browser shows of a link, and is never followed from here.
function outsideLink(kind, value) {
	let target = kind == 'web' ? webAddress(value) : kind == 'tel' ? dialString(value) : value;
	// a # escaped, as it would otherwise start the link's fragment; Peergos escapes it as well
	let href = kind == 'tel' ? 'tel:' + target.replace(/#/g, '%23') : kind == 'mailto' ? 'mailto:' + value.trim() : target;
	return el('a', {class: 'value-link', href: href, text: value, onclick: e => { e.preventDefault(); openOutside(kind, target); }});
}

// A number as a dialler takes it: the digits, +, * and # of a tel: link (RFC 3966), and the pause
// (,) and wait (;) of Android's and Apple's diallers, which RFC 3966 doesn't have, also written p and
// w (RFC 3601). Digits of any script are dialled as 0-9, and a vanity number's capitals, 1-800-FLOWERS,
// as the keys they are on (ITU-T E.161), when there are four or more: fewer, "555-0100 H", are a
// label. A trunk prefix written (0) after the country code is left out, as it isn't dialled from
// abroad (ITU-T E.123); an extension, "ext. 12", "(extn 12)", "x12" or RFC 3966's ";ext=12",
// follows a pause; and a note after the number, "or 555 0199", is left out.
function dialString(value) {
	return value.replace(/\p{Nd}/gu, d => {
		// Unicode puts every script's digits in runs of ten from 0, some runs end to end
		let c = d.codePointAt(0), zero = c;
		while (/\p{Nd}/u.test(String.fromCodePoint(zero - 1)))
			zero--;
		return String((c - zero) % 10);
	}).replace(/^\s*\(?((?:\+|00)\d{1,3})\)?[\s./\u2010-\u2015-]*\(0\)/, '$1').replace(/(\d)[\s(,;.-]*(?:extension|extn?\.?|x)[\s.:=]*(?=\d)/gi, '$1,')
		.replace(/(\d)\s*([pw])\s*(?=[\d*#])/gi, (m, d, c) => d + (c.toLowerCase() == 'p' ? ',' : ';'))
		.replace(/(\d[-.]?)((?:[A-Z]+[-.]?)+)(?!\p{L})/gu, (m, d, word) => word.replace(/[^A-Z]/g, '').length < 4 ? m : d + word.replace(/[A-Z]/g, c => '22233344455566677778889999'[c.charCodeAt(0) - 65]))
		.replace(/^(\D*\d[^\p{L}]*)\p{L}.*/su, '$1').replace(/[^0-9+*#,;]/g, '').replace(/[,;]+$/, '');
}

function openOutside(kind, value) {
	window.parent.postMessage({type: 'openLink', kind: kind, value: value}, hostOrigin);
}

// execCommand on a textarea of its own first: the asynchronous clipboard needs Peergos to let
// this frame write to it, which a server from before it did is without
function copyText(value) {
	let focused = document.activeElement;
	let area = el('textarea', {readonly: '', class: 'offscreen'});
	area.value = value;
	document.body.appendChild(area);
	area.select();
	let copied = false;
	try { copied = document.execCommand('copy'); } catch (e) {}
	area.remove();
	if (focused && focused.isConnected)
		focused.focus();
	if (copied || ! navigator.clipboard)
		return Promise.resolve(copied);
	return navigator.clipboard.writeText(value).then(() => true, () => false);
}

function copyValue(value) {
	copyText(value).then(copied => status(copied ? 'Copied' : "Couldn't copy"));
}

// a contact as text to paste into a message: its name, then each detail named
function contactText(card) {
	let form = cardToForm(card);
	let lines = [displayName(card)];
	let sub = [form.title, form.org != lines[0] ? form.org : ''].filter(x => x.trim()).join(', ');
	if (sub) lines.push(sub);
	form.tels.filter(t => t.value.trim()).forEach(t => lines.push(labelOf(t.kind, TEL_TYPES) + ': ' + t.value));
	form.emails.filter(m => m.value.trim()).forEach(m => lines.push(labelOf(m.kind, PLACE_TYPES) + ' email: ' + m.value));
	form.adrs.forEach(a => {
		let adr = addressLines(a);
		if (adr.length > 0) lines.push(labelOf(a.kind, PLACE_TYPES) + ' address: ' + adr.join(', '));
	});
	form.urls.filter(u => u.value.trim()).forEach(u => lines.push('Website: ' + u.value));
	if (form.bdayRaw.trim()) lines.push('Birthday: ' + birthdayText(form));
	if (form.note.trim()) lines.push('', form.note);
	return lines.join('\n');
}

function copyContact(entry) {
	copyText(contactText(entry.card)).then(copied => status(copied ? 'Contact copied' : "Couldn't copy"));
}

// A file name from a contact's or a book's name, in any language: what is not a letter, a
// digit, - or _ becomes one _, and none is left at either end.
function vcfFileName(name) {
	let base = String(name || '').normalize('NFC').replace(/(?:[^\p{L}\p{M}\p{N}\-_]\p{M}*)+/gu, '_')
		.replace(/^\p{M}+/u, '').replace(/^_+|_+$/g, '');
	return (base || 'contacts') + '.vcf';
}

// Exported as stored, every line as it is. Peergos saves it: a link to the text made here
// would not reach the Android app, which saves it to Downloads itself.
function exportText(name, vcard) {
	window.parent.postMessage({type: 'downloadVcf', filename: vcfFileName(name), vcard: vcard}, hostOrigin);
}

function exportBook() {
	let book = books.find(b => b.id == currentBook);
	let texts = cards.filter(c => ! c.unreadable).map(c => c.text.replace(/^\uFEFF/, '').replace(/\s*$/, '\r\n'));
	exportText(book ? book.name : currentBook, texts.join(''));
}

// ------------------------------------------------------------------ menus

// One menu at a time, by the button that opened it; on a phone a sheet from the bottom edge,
// as Android's own are. Escape, Tab, or a click or tap beside it, closes it, and the focus
// goes back to that button. The arrow keys go through what is in it.
let menu = null;

function phoneWidth() {
	return window.matchMedia('(max-width: 760px)').matches;
}

// items: {icon, label, action, note, current, checked, danger}, '-' between groups, {heading}
// over one; an item with checked is one of a choice, its group named by the heading over it
function openMenu(anchor, title, items, alignLeft) {
	closeMenu(false);
	let sheet = phoneWidth();
	let list = el('div', {class: 'menu', role: 'menu', 'aria-label': title});
	let group = list;
	items.filter(i => i).forEach(i => {
		if (i == '-') {
			group = list;
			list.appendChild(el('div', {class: 'separator', role: 'separator'}));
		} else if (i.heading) {
			list.appendChild(el('div', {class: 'menu-heading', role: 'presentation', text: i.heading}));
			group = list.appendChild(el('div', {class: 'menu', role: 'group', 'aria-label': i.heading}));
		} else {
			let choice = i.checked != null;
			let b = el('button', {type: 'button', role: choice ? 'menuitemradio' : 'menuitem', class: 'menu-item' + (i.danger ? ' danger' : ''),
				[choice ? 'aria-checked' : 'aria-current']: String(choice ? i.checked : !! i.current), onclick: () => { closeMenu(true); i.action(); }},
				[icon(i.icon), el('span', {class: 'name', text: i.label}), i.note ? el('span', {class: 'note', text: i.note}) : null]);
			b.disabled = ! i.action;
			group.appendChild(b);
		}
	});
	let panel = el('div', {class: sheet ? 'sheet' : 'popover'}, [sheet ? el('h2', {text: title}) : null, list]);
	let layer = el('div', {class: 'menu-layer' + (sheet ? ' with-scrim' : '')}, [panel]);
	layer.onclick = e => {
		if (e.target == layer)
			closeMenu(true);
	};
	panel.onkeydown = e => menuKey(e, list);
	document.body.appendChild(layer);
	menu = {layer: layer, anchor: anchor, sheet: sheet};
	anchor.setAttribute('aria-expanded', 'true');
	if (! sheet) {
		// below the button, and above it where there is no room below; inside the window
		let r = anchor.getBoundingClientRect(), m = panel.getBoundingClientRect();
		let left = alignLeft ? r.left : r.right - m.width;
		let top = r.bottom + 4 + m.height <= innerHeight - 8 || r.top - 4 - m.height < 8 ? r.bottom + 4 : r.top - 4 - m.height;
		panel.style.left = Math.max(8, Math.min(left, innerWidth - m.width - 8)) + 'px';
		panel.style.top = Math.max(8, Math.min(top, innerHeight - m.height - 8)) + 'px';
	}
	let first = list.querySelector('.menu-item:not(:disabled)');
	if (first) first.focus();
}

function closeMenu(refocus) {
	if (menu == null)
		return;
	let closing = menu;
	menu = null;
	closing.layer.remove();
	closing.anchor.setAttribute('aria-expanded', 'false');
	if (refocus && closing.anchor.isConnected)
		closing.anchor.focus();
}

function menuKey(e, list) {
	let items = Array.from(list.querySelectorAll('.menu-item:not(:disabled)'));
	let at = items.indexOf(document.activeElement);
	let go = i => { e.preventDefault(); items[(i + items.length) % items.length].focus(); };
	if (e.key == 'Escape') {
		e.preventDefault();
		closeMenu(true);
	} else if (e.key == 'Tab') {
		closeMenu(true);
	} else if (items.length == 0) {
		return;
	} else if (e.key == 'ArrowDown') {
		go(at + 1);
	} else if (e.key == 'ArrowUp') {
		go(at < 0 ? -1 : at - 1);
	} else if (e.key == 'Home') {
		go(0);
	} else if (e.key == 'End') {
		go(-1);
	}
}

// the open book's own: where the rail of books isn't shown, importing into it too
function bookMenu(anchor, withImport) {
	let book = books.find(b => b.id == currentBook);
	let ready = ! loading && ! loadFailed;
	openMenu(anchor, book ? book.name : 'Address book', [
		withImport ? {icon: 'upload', label: 'Import .vcf', action: chooseImport} : null,
		{icon: 'download', label: 'Export as .vcf', action: ready && cards.some(c => ! c.unreadable) ? exportBook : null},
		{icon: 'edit', label: 'Rename', action: renameBook},
		'-',
		{heading: 'Sort by'},
		{icon: sortBy == 'first' ? 'check' : '', label: 'First name', checked: sortBy == 'first', action: () => setSort('first')},
		{icon: sortBy == 'last' ? 'check' : '', label: 'Last name', checked: sortBy == 'last', action: () => setSort('last')},
		'-',
		{heading: 'Name format'},
		{icon: nameOrder == 'first' ? 'check' : '', label: 'First name first', checked: nameOrder == 'first', action: () => setNameOrder('first')},
		{icon: nameOrder == 'last' ? 'check' : '', label: 'Last name first', checked: nameOrder == 'last', action: () => setNameOrder('last')},
		'-',
		{icon: 'trash', label: 'Delete address book', danger: true, action: currentBook == DEFAULT_BOOK ? null : deleteBook}
	]);
}

// where the rail isn't shown: the books and labels, to pick one, and a new book or an import
function booksMenu(anchor) {
	let labels = labelCounts();
	let items = books.map(b => ({icon: 'book', label: b.name, current: b.id == currentBook && currentLabel == null,
		note: b.id == currentBook && ! loading && ! loadFailed ? String(cards.length) : null,
		action: () => b.id == currentBook && currentLabel != null ? pickLabel(null) : openBook(b.id)}));
	if (labels.length > 0)
		items = items.concat(['-', {heading: 'Labels'}], labels.map(([label, count]) =>
			({icon: 'tag', label: label, current: label == currentLabel, note: String(count), action: () => pickLabel(label)})));
	openMenu(anchor, 'Address books', items.concat(['-',
		{icon: 'plus', label: 'New address book', action: newBook},
		{icon: 'upload', label: 'Import .vcf', action: chooseImport}]), true);
}

function chooseImport() {
	document.getElementById('importFile').click();
}

// files whose contact is on its way to another book: a second move of one would copy it twice
let moving = new Set();

function contactMenu(anchor, entry) {
	let others = books.filter(b => b.id != currentBook);
	openMenu(anchor, displayName(entry.card), [
		{icon: 'download', label: 'Export as .vcf', action: () => exportText(displayName(entry.card), entry.text)},
		{icon: 'copy', label: 'Copy contact as text', action: () => copyContact(entry)},
		others.length > 0 ? '-' : null,
		others.length > 0 ? {icon: 'book', label: 'Move to another book…', action: moving.has(entry.file) ? null : () => moveMenu(anchor, entry)} : null,
		'-',
		{icon: 'trash', label: 'Delete contact', danger: true, action: () => deleteContact(entry)}
	]);
}

function moveMenu(anchor, entry) {
	openMenu(anchor, 'Move to', books.map(b => ({icon: 'book', label: b.name, current: b.id == currentBook,
		note: b.id == currentBook ? 'Here now' : null,
		action: b.id == currentBook ? null : async () => {
			if (moving.has(entry.file))
				return;
			moving.add(entry.file);
			status('Moving', true);
			try {
				await moveContact(entry, b.id);
			} finally {
				moving.delete(entry.file);
			}
		}})));
}

// ------------------------------------------------------------------ editing

function kindSelect(choices, value, label, onchange) {
	let s = el('select', {'aria-label': label, onchange: e => onchange(e.target.value)},
		choices.map(c => el('option', {value: c[0], text: c[1]})));
	s.value = value;
	return s;
}

// A field that wraps rather than scrolls sideways, so the end of a long company name or email
// address stays in sight. It is one line of text all the same: Enter saves, as it does in any
// other field, and a line break pasted in is a space.
function fitHeight(area) {
	area.style.height = '';
	if (area.scrollHeight > 0)
		area.style.height = (area.scrollHeight + area.offsetHeight - area.clientHeight) + 'px';
}

function renderForm(entry) {
	closeMenu(false);
	showDetailPane(true);
	let pane = document.getElementById('detail');
	pane.innerHTML = '';
	let form = entry ? cardToForm(entry.card) : {family: '', given: '', prefix: '', suffix: '', nick: '', org: '', title: '', bday: '', bdayRaw: '', note: '',
		tels: [{kind: 'cell', value: ''}], emails: [{kind: 'home', value: ''}], adrs: [], urls: [], cats: currentLabel != null ? [currentLabel] : []};
	// what the form holds, less rows left blank: adding one and typing nothing in it changes nothing
	let snapshot = () => JSON.stringify(form, (k, v) => k == 'orig' ? undefined : Array.isArray(v)
		? v.filter(x => typeof x != 'object' || Object.keys(x).some(f => f != 'kind' && f != 'orig' && String(x[f]).trim())) : v);
	let unedited = snapshot();
	// a birthday the date box can't show (below), as the form opens: not one cleared in the box
	let bdayUnshown = form.bdayRaw && ! form.bday;
	// what else a contact can have, shown once it has it or it is added
	let extra = new Set(['nick', 'prefix', 'bday', 'url', 'cats', 'note'].filter(k =>
		k == 'prefix' ? form.prefix || form.suffix : k == 'bday' ? form.bdayRaw : k == 'url' ? form.urls.length : k == 'cats' ? form.cats.length : form[k]));

	let save = el('button', {class: 'primary', type: 'submit', text: 'Save'});
	let unsaved = el('span', {class: 'unsaved', text: 'Unsaved changes'});
	unsaved.hidden = true;
	let changed = () => unsaved.hidden = snapshot() == unedited;
	editing = {changed: () => ! save.disabled && snapshot() != unedited, cancel: () => cancel()};

	let input = (obj, key, attrs) => {
		let i = el('input', Object.assign({type: 'text', autocomplete: 'off', oninput: e => { obj[key] = e.target.value; changed(); }}, attrs));
		i.value = obj[key];
		return i;
	};
	let wrapping = (obj, key, attrs) => {
		let area = el('textarea', Object.assign({rows: '1', class: 'wrapping', autocomplete: 'off',
			oninput: e => {
				let value = e.target.value.replace(/[\r\n]+/g, ' ');
				if (value != e.target.value) e.target.value = value;
				obj[key] = value;
				fitHeight(e.target);
				changed();
			},
			onkeydown: e => {
				// Safari's Enter that ends a composition has isComposing false, keyCode 229
				if (e.key == 'Enter' && ! e.isComposing && e.keyCode != 229) {
					e.preventDefault();
					save.click();
				}
			}}, attrs));
		area.value = obj[key];
		return area;
	};
	let field = (label, control, cls) => el('label', {class: 'field' + (cls ? ' ' + cls : '')}, [el('span', {class: 'field-name', text: label}), control]);
	// the focus goes to the next row's remove, or the last one left, or to where another is added,
	// rather than to the page
	let remove = (list, item, label) => iconButton('close', label, e => {
		let group = '[data-group="' + e.currentTarget.closest('[data-group]').dataset.group + '"]', at = list.indexOf(item);
		list.splice(at, 1);
		draw();
		changed();
		let left = body.querySelectorAll(group + ' .remove');
		(left[Math.min(at, left.length - 1)] || body.querySelector(group + ' .add') || body.querySelector('.add-field')).focus();
	}, 'remove');
	let addButton = (label, onclick) => button(label, 'plus', {class: 'link add', onclick: onclick});
	// a new row's first field takes the focus, so it can be typed into straight away
	let addTo = (list, item, group) => () => {
		list.push(item());
		draw();
		changed();
		let fields = body.querySelectorAll('[data-group="' + group + '"] .item');
		let last = fields[fields.length - 1];
		if (last) last.querySelector('input, textarea').focus();
	};

	let body = el('div', {class: 'edit-body'});
	let labelInput = null, commitLabel = null;
	// the picture: form.photo is left out until one is picked, or the card's is removed
	// the last picked is the one kept, however long the one before takes to read
	let stored = entry ? photoUrl(entry.card) : null, picking = Promise.resolve(), picked = 0;
	let photoInput = el('input', {type: 'file', accept: 'image/*', hidden: '', onchange: () => {
		let file = photoInput.files[0];
		photoInput.value = '';
		if (! file)
			return;
		let mine = ++picked;
		picking = contactPicture(file).then(url => { if (mine == picked) setPhoto(url); }, () => {
			if (mine != picked)
				return;
			status("Couldn't read that picture. Try a JPEG or PNG");
			return false;
		});
	}});
	// only the picture is drawn again, and its button takes the focus unless a field has it by then
	let setPhoto = url => {
		picking = Promise.resolve();
		form.photo = url == stored ? undefined : url;
		let field = body.querySelector('.photo-field'), active = document.activeElement;
		let elsewhere = active && active != document.body && ! field.contains(active);
		field.replaceWith(photoField());
		changed();
		if (! elsewhere)
			body.querySelector('.photo-field button').focus();
	};
	let photoField = () => {
		let shown = form.photo !== undefined ? form.photo : stored;
		return el('div', {class: 'photo-field'}, [
			shown ? el('img', {class: 'avatar big', src: shown, alt: ''}) : el('div', {class: 'avatar big no-photo', 'aria-hidden': 'true'}, [icon('camera')]),
			el('div', {class: 'photo-actions'}, [
				button(shown ? 'Change photo' : 'Add photo', 'camera', {class: 'link', onclick: () => photoInput.click()}),
				shown ? button('Remove photo', 'trash', {class: 'link', onclick: () => { picked++; setPhoto(null); }}) : null
			])
		]);
	};
	let draw = () => {
		body.innerHTML = '';
		body.appendChild(photoField());
		let names = [field('First name', wrapping(form, 'given', {name: 'given'})), field('Last name', wrapping(form, 'family', {name: 'family'}))];
		if (extra.has('prefix'))
			names.push(field('Name prefix', wrapping(form, 'prefix', {name: 'prefix'})), field('Name suffix', wrapping(form, 'suffix', {name: 'suffix'})));
		names.push(field('Company', wrapping(form, 'org', {name: 'org'})), field('Job title', wrapping(form, 'title', {name: 'title'})));
		body.appendChild(el('div', {class: 'pair'}, names));
		if (extra.has('nick'))
			body.appendChild(field('Nickname', wrapping(form, 'nick', {name: 'nick'})));

		body.appendChild(el('fieldset', {'data-group': 'tel'}, [el('legend', {text: 'Phone'})].concat(
			form.tels.map(t => el('div', {class: 'item'}, [
				input(t, 'value', {type: 'tel', 'aria-label': 'Phone'}),
				kindSelect(TEL_TYPES, t.kind, 'Kind of phone', v => { t.kind = v; changed(); }),
				remove(form.tels, t, 'Remove phone')])),
			[addButton('Add phone', addTo(form.tels, () => ({kind: 'cell', value: ''}), 'tel'))])));

		body.appendChild(el('fieldset', {'data-group': 'email'}, [el('legend', {text: 'Email'})].concat(
			form.emails.map(m => el('div', {class: 'item'}, [
				wrapping(m, 'value', {inputmode: 'email', 'aria-label': 'Email', spellcheck: 'false', autocapitalize: 'off'}),
				kindSelect(PLACE_TYPES, m.kind, 'Kind of email', v => { m.kind = v; changed(); }),
				remove(form.emails, m, 'Remove email')])),
			[addButton('Add email', addTo(form.emails, () => ({kind: 'home', value: ''}), 'email'))])));

		body.appendChild(el('fieldset', {'data-group': 'adr'}, [el('legend', {text: 'Address'})].concat(
			form.adrs.map(a => el('div', {class: 'item address'}, [
				el('div', {class: 'address-head'}, [
					kindSelect(PLACE_TYPES, a.kind, 'Kind of address', v => { a.kind = v; changed(); }),
					remove(form.adrs, a, 'Remove address')]),
				field('Street', wrapping(a, 'street')),
				el('div', {class: 'pair'}, [field('Postcode', input(a, 'code')), field('City', input(a, 'city'))]),
				el('div', {class: 'pair'}, [field('Region', input(a, 'region')), field('Country', input(a, 'country'))])])),
			[addButton('Add address', addTo(form.adrs, () => ({kind: 'home', street: '', city: '', region: '', code: '', country: ''}), 'adr'))])));

		// one the date box can't show, as without a year, is shown as it is, to keep or remove
		if (extra.has('bday') && bdayUnshown && ! form.bdayRemoved)
			body.appendChild(el('div', {class: 'with-remove', 'data-group': 'bday'}, [
				field('Birthday', el('input', {type: 'text', readonly: '', value: birthdayText(form), name: 'bday'}), 'short'),
				iconButton('close', 'Remove birthday', () => { form.bdayRemoved = true; draw(); changed(); }, 'remove')]));
		else if (extra.has('bday'))
			body.appendChild(field('Birthday', input(form, 'bday', {type: 'date', name: 'bday'}), 'short'));
		if (extra.has('url'))
			form.urls.forEach(u => body.appendChild(el('div', {class: 'with-remove', 'data-group': 'url'}, [
				field('Website', wrapping(u, 'value', {inputmode: 'url', spellcheck: 'false', autocapitalize: 'off', name: 'url'})),
				remove(form.urls, u, 'Remove website')])));
		if (extra.has('cats'))
			body.appendChild(labelsField());
		if (extra.has('note')) {
			let note = el('textarea', {rows: '4', name: 'note', placeholder: 'Add a note', oninput: e => { form.note = e.target.value; changed(); }});
			note.value = form.note;
			body.appendChild(field('Note', note));
		}

		let more = [
			extra.has('nick') ? null : {key: 'nick', icon: 'person', label: 'Nickname'},
			extra.has('prefix') ? null : {key: 'prefix', icon: 'person', label: 'Name prefix and suffix'},
			extra.has('bday') ? null : {key: 'bday', icon: 'cake', label: 'Birthday'},
			{key: 'url', icon: 'globe', label: 'Website'},
			extra.has('cats') ? null : {key: 'cats', icon: 'tag', label: 'Labels'},
			extra.has('note') ? null : {key: 'note', icon: 'text', label: 'Note'}
		].filter(x => x);
		let addField = el('button', {type: 'button', class: 'add-field', 'aria-haspopup': 'menu', 'aria-expanded': 'false', onclick: e =>
			openMenu(e.currentTarget, 'Add field', more.map(m => ({icon: m.icon, label: m.label, action: () => showField(m.key)})), true)},
			[icon('plus'), el('span', {text: 'Add field'}), icon('chevron')]);
		body.appendChild(el('div', {}, [addField]));
		requestAnimationFrame(() => body.querySelectorAll('textarea.wrapping').forEach(fitHeight));
	};
	let showField = key => {
		extra.add(key);
		if (key == 'url')
			form.urls.push({value: ''});
		draw();
		changed();
		let shown = key == 'url' ? Array.from(body.querySelectorAll('[name="url"]')).pop()
			: key == 'cats' ? labelInput : body.querySelector('[name="' + key + '"]');
		if (shown) shown.focus();
	};

	// Labels as chips, each with its own remove; a new one is typed, and added with Enter or a
	// comma, picked from those the book already has, or added as the field is left.
	let labelsField = () => {
		let chips = el('div', {class: 'chips'});
		let suggestions = el('datalist', {id: 'labelSuggestions'}, labelCounts().map(([l]) => el('option', {value: l})));
		labelInput = el('input', {type: 'text', class: 'chip-input', list: 'labelSuggestions', autocomplete: 'off', 'aria-label': 'Add a label', placeholder: 'Add a label'});
		let drawChips = () => {
			chips.innerHTML = '';
			form.cats.forEach(c => chips.appendChild(el('span', {class: 'chip'}, [el('span', {text: c}),
				iconButton('close', 'Remove label ' + c, () => { form.cats.splice(form.cats.indexOf(c), 1); drawChips(); changed(); labelInput.focus(); })])));
			chips.appendChild(labelInput);
		};
		let commit = () => {
			labelInput.value.split(',').map(v => v.trim()).filter(v => v && ! form.cats.includes(v)).forEach(v => form.cats.push(v));
			if (labelInput.value) {
				labelInput.value = '';
				drawChips();
				changed();
			}
		};
		labelInput.onkeydown = e => {
			// a key that is part of composing a character, as in the fields
			if (e.isComposing || e.keyCode == 229)
				return;
			if (e.key == 'Enter' || e.key == ',') {
				e.preventDefault();
				commit();
				labelInput.focus();
			} else if (e.key == 'Backspace' && labelInput.value == '' && form.cats.length > 0) {
				form.cats.pop();
				drawChips();
				changed();
				labelInput.focus();
			}
		};
		// a label picked from the suggestions is added as it is picked
		labelInput.oninput = e => {
			if ((e.inputType == 'insertReplacementText' || e.inputType == null) && Array.from(suggestions.options).some(o => o.value == labelInput.value)) {
				commit();
				labelInput.focus();
			}
		};
		labelInput.onblur = commit;
		commitLabel = commit;
		drawChips();
		return el('div', {class: 'field'}, [el('span', {class: 'field-name', id: 'labelsName', text: 'Labels'}),
			el('div', {class: 'chips-box', role: 'group', 'aria-labelledby': 'labelsName', onclick: e => { if (e.target == e.currentTarget) labelInput.focus(); }}, [chips]), suggestions]);
	};
	draw();

	let cancel = async () => {
		if (unsavedForm() && ! await discard())
			return;
		paneVersion++;
		if (! entry)
			selectedFile = null;
		renderDetail();
	};
	// One save at a time: a second click, or Enter, while the first is on its way would save a new
	// contact twice, as two contacts.
	let element = el('form', {class: 'edit', autocomplete: 'off', onsubmit: e => {
		e.preventDefault();
		if (save.disabled)
			return;
		if (labelInput)
			commitLabel();
		let empty = !form.given.trim() && !form.family.trim() && !form.org.trim()
			&& !form.tels.some(t => t.value.trim()) && !form.emails.some(m => m.value.trim());
		if (empty) {
			status('Add a name, company, phone or email');
			return;
		}
		save.disabled = true;
		save.textContent = 'Saving…';
		saveContact(form, entry, picking).finally(() => {
			save.disabled = false;
			save.textContent = 'Save';
		});
	}}, [
		el('div', {class: 'edit-bar'}, [
			iconButton('close', 'Close without saving', cancel, 'close'),
			el('h1', {text: entry ? 'Edit contact' : 'New contact'}),
			unsaved,
			el('button', {type: 'button', class: 'cancel', text: 'Cancel', onclick: cancel}),
			save
		]),
		body,
		photoInput
	]);
	pane.appendChild(element);
	pane.scrollTop = 0;
	let first = body.querySelector('textarea, input');
	if (first) first.focus();
}

window.addEventListener('resize', () => {
	document.querySelectorAll('#detail textarea.wrapping').forEach(fitHeight);
	fitIndex();
	if (menu != null && menu.sheet != phoneWidth())
		closeMenu(false);
	// a turn to or from a phone's width changes what Back closes
	armBack();
});

let statusTimer = null, statusDelay = 0;
// A message with an action, such as Undo, stays for 10 seconds, and while the pointer or the focus is on it.
function status(message, sticky, action) {
	let s = document.getElementById('status');
	s.textContent = message;
	if (action)
		s.appendChild(el('button', {type: 'button', class: 'status-action', text: action.label, onclick: () => {
			clearTimeout(statusTimer);
			s.style.display = 'none';
			action.run();
		}}));
	s.style.display = 'flex';
	statusDelay = sticky ? 0 : action ? 10000 : 3000;
	hideStatusLater();
}

function hideStatusLater() {
	clearTimeout(statusTimer);
	if (statusDelay)
		statusTimer = setTimeout(() => document.getElementById('status').style.display = 'none', statusDelay);
}

['mouseenter', 'focusin'].forEach(type => document.getElementById('status').addEventListener(type, () => {
	if (document.querySelector('#status button')) clearTimeout(statusTimer);
}));
['mouseleave', 'focusout'].forEach(type => document.getElementById('status').addEventListener(type, () => {
	if (document.querySelector('#status button')) hideStatusLater();
}));

// ------------------------------------------------------------------ Back

// Android's Back, as a browser's, goes back through the page's history, and with no entry of the
// app's there leaves it. So a menu, or on a phone a contact or its form over the list, puts one
// there as it opens, and Back closes it, as in the Calendar, rather than leaving the app. One closed
// some other way takes its entry back, or the next Back would do nothing. Android skips an entry
// pushed with no tap behind it, as the one put back after a Back for what is still open is, so
// a second Back in a row can still leave, as in the Calendar.
function backCloses() {
	if (menu != null)
		return () => closeMenu(true);
	if (! phoneWidth() || ! document.getElementById('app').classList.contains('show-detail'))
		return null;
	return editing ? editing.cancel : closeDetail;
}

let unarming = false;

function armBack() {
	let ours = history.state && history.state.addressBookBack;
	if (backCloses() && ! ours)
		history.pushState({addressBookBack: true}, '');
	else if (! backCloses() && ours && ! unarming) {
		unarming = true;
		history.back();
	}
}

new MutationObserver(armBack).observe(document.body, {attributes: true, attributeFilter: ['class'], subtree: true, childList: true});
window.addEventListener('popstate', () => {
	let close = ! unarming && backCloses();
	unarming = false;
	if (close)
		close();
	armBack();
});

// ------------------------------------------------------------------ start

function applyTheme(theme) {
	document.documentElement.setAttribute('data-theme', theme == 'dark-mode' ? 'dark' : 'light');
}

async function start() {
	try {
		await loadBooks();
	} catch (e) {
		document.getElementById('contacts').innerHTML = '';
		document.getElementById('contacts').appendChild(el('li', {class: 'empty', text: 'Could not reach your contacts'}));
		return;
	}
	let remembered = null;
	try { remembered = localStorage.getItem('addressbook.book'); } catch (e) {}
	await openBook(books.some(b => b.id == remembered) ? remembered : DEFAULT_BOOK);
}

document.querySelectorAll('i[data-icon]').forEach(i => i.replaceWith(icon(i.dataset.icon)));
document.getElementById('newBookButton').addEventListener('click', () => newBook());
document.getElementById('bookSwitch').addEventListener('click', e => booksMenu(e.currentTarget));
document.getElementById('bookMenuButton').addEventListener('click', e => bookMenu(e.currentTarget, true));
document.getElementById('newContactButton').addEventListener('click', () => newContact());
document.getElementById('newContactFab').addEventListener('click', () => newContact());
document.getElementById('importButton').addEventListener('click', () => chooseImport());
document.getElementById('importFile').addEventListener('change', e => importFiles(e.target));
document.getElementById('search').addEventListener('input', () => renderContacts());

// the theme the page was opened in, until the host's first ping, which starts it
applyTheme(new URL(window.location.href).searchParams.get('theme'));
window.parent.postMessage({type: 'hello'}, hostOrigin);
