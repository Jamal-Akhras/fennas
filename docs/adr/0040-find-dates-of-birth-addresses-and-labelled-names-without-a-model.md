# ADR 0040: Find dates of birth, addresses and labelled names without a model

Date: 2026-12-09 · Status: Accepted, amends [ADR 0012](0012-redact-personal-data.md), [ADR 0013](0013-custom-detectors.md) and [ADR 0036](0036-check-every-string-in-a-request.md)

## Context

The built-in detectors ([ADR 0012](0012-redact-personal-data.md),
[ADR 0039](0039-take-secret-patterns-from-a-maintained-rule-set.md)) find
values with a shape: email addresses, card numbers, IBANs, national ID
numbers, phone numbers, IP addresses and keys. A date of birth, a postal
address and a person's name go out as written. ADR 0012 left them for later:
"names and addresses have no shape and need language models to find".

Half of that turned out to be wrong. Most dates of birth, addresses and many
names are labelled by the text around them, and the label can be read
without a model:

- **A date of birth** is a date under a birth key (`dob`, `date_of_birth`)
  or after a birth word ("born on", "DOB:"). A model does not know a birth
  date either: the small transformer measured below has only a date label.
- **An address** has a house number and a street word ("12 Baker Street"),
  sits under an address key, or ends in a postcode.
- **A labelled name** sits under a `first_name` key, after `Name:`, `Dear`,
  `Mr` or "Kind regards", in an email's display name, or repeats a name
  already found in the same text.

These cues were measured on 2026-12-08 with about 300 lines of regular
expressions, tuned once and then frozen, on held-out documents:

| Set | Date of birth R / P | Address R / P | Name R / P |
|---|---|---|---|
| Nemotron-PII, form-like documents | 0.98 / 0.99 | 0.92 / 0.94 | 0.87 / 0.84 |
| Nemotron-PII, prose | 0.98 / 0.99 | 0.86 / 0.98 | 0.39 / 0.91 |
| Gretel PII masking, validation | 0.70 / 0.99 | 0.79 / 0.94 | 0.43 / 0.81 |
| WNUT-17, real social posts | | | 0.01 / 0.56 |

R is the share of true values found, P the share of findings that were
true. Gretel labels many ordinary dates as dates of birth, which explains
most of its 0.70.

What cues cannot find is a bare name in a sentence: "ask Priya about the
invoice". Nothing labels her. The options for that were measured too:

- **Name lists** (US Census names) raise prose recall from 0.39 to 0.77, but
  cut precision on Gretel from 0.81 to 0.59 and more than double the false
  matches on Fennas's own docs (5.5 to 12.7 per 50 KB). A list cannot tell
  Grace, Will, Mark or Paris from words and places: 6.4% of the Census given
  names are common English words and 7.3% are place names. It misses names
  it does not hold ("Priya" is not in it), the lists are American, and the
  Census pages state no terms of use.
- **A classical tagger** (CRF, maximum entropy, the older NLP way) is still a
  trained model. Every pretrained one is GPL or was trained on research-only
  or LDC-licensed data (CoNLL-2003, OntoNotes, ACE). Using one means training
  and maintaining our own.
- **A small transformer** (gravitee bert-small-pii, 29 MB, Apache-2.0) finds
  0.84 of prose names at 0.94 precision, but takes about 140 ms per 1,000
  characters on four threads of a laptop, against about 3 ms for the cues in
  unoptimised Python, and needs native libraries, a model file, its own
  time limit, a cache and a separate image.

## Decision

### Three built-in detectors, in core, with no model and no dependency

| Detector | Finds | Placeholder |
|---|---|---|
| `date-of-birth` | A date under a birth key or label, or the first date within 40 characters after a birth word | `[DATE_OF_BIRTH_1]` |
| `address` | A house number with a street word, a street word with a house number, a PO box, a UK postcode, a US "City, ST 12345", or an address-like value under an address key or label | `[ADDRESS_1]` |
| `person` | A name under a person key or label, after a title, salutation, sign-off or "my name is", in an email's display name, matching the parts of an email's local part, and every repeat of a name found in the same text | `[PERSON_1]` |

- **They are ordinary built-in detectors.** Policies name them in `redact`
  and `refuse` for data classes, placeholders restore in answers and streams,
  and the audit trail counts them by name, as for every detector.
- **They live in `fennas-core`** as regular expressions over the text, word
  tables in a data file, and a few checks in Java. They check
  `fennas.max-scan-time`, like custom patterns.
- **A key is a cue where the walk knows it.** Tool-call arguments and tool
  inputs are JSON that Fennas parses ([ADR 0036](0036-check-every-string-in-a-request.md));
  each string value is redacted with the name of its key, so `"first_name":
  "Jane"` is a name and `"title": "Jane"` is not. JSON, XML, `Key: value`
  lines and tables written inside text are read the same way.
- **A bare `name` key or `Name:` label counts only when its value looks like
  a person's full name**: two to four capitalised words, no digits, and no
  word that marks a company or product. On Fennas's own config, the measured
  rules took `name: fennas` and `provider: anthropic` for people; those keys
  no longer can.
- **`fennas init` does not switch them on.** A placeholder for a name changes
  what the model reads more than one for an email address does.

### Only on text Fennas can rewrite

**These three detectors do not run on fixed strings** (tool names, a
schema's structure, `messages[].name`, extra and unknown fields), where ADR
0036 refuses the request for any match. They run on all text Fennas can
rewrite. The numbers decide it:

- **Their false matches are those of a heuristic, not of a checksum.** On
  Fennas's own non-personal text the measured rules found 0.5 false matches
  per 50 KB of Java, 5.5 per 50 KB of Markdown and 23 per 50 KB of YAML and
  JSON. Fixed strings are mostly config-like. Name precision was 0.81 to 0.91
  on held-out sets: one name match in six to eleven was wrong. In a fixed
  string, each of those would refuse a request.
- **Their cues are rarely inside a fixed string.** A fixed string is checked
  on its own, without its key, so the strongest cue, the key, is not there.
  What remains are the street and date shapes, which add little.

An application that puts a name in a tool name or an unknown field therefore
sends it, even under a policy that refuses `person`. The docs say so.

### Languages

**The first version ships the word tables for English only,** the only
language measured against labelled sets. The tables are data: titles,
salutations, sign-offs, "my name is", birth words, month names, street words
and the labels of forms. **Tables for other languages are added one at a
time, each after a native speaker has read it.** A language is not shipped
unread.

Structure works in any language, with or without a table: keys and labels,
`Key: value` lines, tables, email display names, house numbers, numeric dates
and postcode shapes. All the tables that ship apply to every text; there is
no language detection.

### Postcodes

The first version knows postcodes only where they are unambiguous or
anchored: a UK postcode and a US state with its ZIP code. The street-line
formats of other countries, the postcode and city at the end of a street
line, come with their languages. Google's libaddressinput publishes postcode
patterns for about 240 countries (CC-BY-4.0); a generated data file from it
is a later change. Most of those patterns are plain digit runs, such as five
digits for Germany, France, Spain and Italy, which match order numbers and
years unless an address line anchors them, so on their own they add little
now.

### Measured, with the bar set before measuring

A script outside the product runs the Java detectors on the same held-out
sets, on Fennas's own docs, code and config, on a set of texts made to look
personal without being so, and times them. The bar for each detector is set
in the plan before the measurement. **A detector that misses its bar does not
ship; the others do.** The numbers and the method are published in the docs
whether a detector passes or not.

### A model for bare names in prose is planned as a later, optional second tier

A model would find bare names in prose, the gap this record leaves. A later
record is planned to add a model as an optional second tier that adds names
found in message text to `person`, leaving dates of birth and addresses to
these detectors. It would need a way for another module to supply a detector
to core, which this record does not add. This record does not decide it.

## Alternatives considered

- **A transformer model in an optional module** (the first plan for this
  record). It finds prose names (0.84 on Nemotron prose, 0.57 on real posts),
  but costs about 50 times the CPU of the cues, needs native libraries in a
  separate image, its own time limit and cache, and a model whose training
  data must be checked. It adds nothing for dates of birth, which it cannot
  tell from other dates.
- **Name lists.** They double prose recall and double the false matches,
  carry an American bias, and have no stated terms. A list of 160,000
  surnames also needs its own loader, since the `terms` detector stops at
  10,000.
- **A classical tagger trained by us** on Nemotron-PII and Gretel with
  OpenNLP. Pure Java and Apache-licensed, but it is a model we would train,
  measure and maintain on synthetic text, which the owner ruled out, and
  nothing published says how it does on real prompts.
- **Running them on fixed strings, as ADR 0036 does for every detector.** A
  name in a tool name would be refused under a refuse policy, but every false
  match in a schema or an extra field would refuse a request, and the key
  cue that makes them precise is not in a fixed string.
- **Running only `date-of-birth` and `address` on fixed strings,** which are
  the more precise. It splits one rule into two for little gain: two of the
  six false matches in Fennas's YAML were addresses under an `address` key.
- **One `personal-data` detector for all three.** Simpler to configure, but
  a team may want to redact addresses and leave names, and the placeholders
  would not say what was replaced.
- **Word tables for seven languages in the first version.** Words differ per
  language, and a wrong word costs missed data or false matches. Only English
  is measured, so the others wait for a native speaker each.
- **Postcode patterns for every country now.** See "Postcodes" above.

## Consequences

- **Policies can redact or refuse dates of birth, addresses and labelled
  names,** with the same placeholders, restoring, streaming and audit counts
  as the other detectors. No new setting, no dependency, no new image.
- **`person` finds names the text labels and misses bare names in prose.**
  The docs say so plainly: "finds names the text labels; does not find a bare
  name in a sentence".
- **Refusing `person` is risky:** a salutation to a role ("Dear
  Policyholder") or a company after a title can be taken for a name. The docs
  recommend `redact`.
- **The names `date-of-birth`, `address` and `person` are taken.** A config
  that defines its own detector with one of these names does not load; the
  message says to rename it, and the changelog says so.
- **Every request with these detectors on pays a little more scan time,**
  within `fennas.max-scan-time`.
- **Tool arguments are redacted with their keys as cues,** which is new: a
  value's key can now decide what it is.
- **A detector that misses its bar is not in the release,** and the
  published numbers say which one and by how much.

### The limits that remain

- **A bare name in a sentence** ("ask Priya about the invoice", "Kim is out
  today") is not found. Measured: 0.39 of names in Nemotron prose and 0.01
  in WNUT-17's real posts were found by cues.
- **A name, address or date of birth in a fixed string** is sent, under any
  policy.
- **An address without a house number or a street word** ("417 Broadway",
  "Kichik Qala 15", "House 35, Road 8, Block B") is missed: address recall
  was 0.79 to 0.92. So are street lines whose words are in a language that has
  no table yet, and postcode formats other than the UK and US forms.
- **A date of birth with no birth word or key** ("Priya, 14/03/1990") is
  missed, and so is a year alone ("born in 1990"). A birth word in a language
  without a table is not read; a key such as `date_of_birth` is.
- **Only English words ship,** and only English is measured against labelled
  real-shaped sets. In another language, the structure still works and the
  words do not.
- **The held-out sets are synthetic.** Their generators write forms, letters
  and "born on" sentences, which flatters cue-based detection.
