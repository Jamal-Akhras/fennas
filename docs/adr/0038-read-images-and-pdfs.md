# ADR 0038: Read images and PDFs

> **0.2.0 release scope:** The bundled native image reader is an experimental
> beta, off by default. Set `fennas.attachments.enabled=true` at startup only
> on a gateway restricted to trusted image sources. Untrusted-image OCR is not
> supported while the [native advisory](../releases/0.2.0.md#gates-before-tagging)
> remains unresolved. With the reader off, attachments that require inspection
> are refused. The bundled reader inspects images only. It refuses
> inline PDFs before decoding them because the bundled PDFBox 3.0.8 release is
> affected by [PDFBOX-6265](https://issues.apache.org/jira/browse/PDFBOX-6265).
> PDFBox remains a dependency for the image label font; the PDF parser below is
> tested offline and is not in the production reader. Policies requiring
> inspection refuse these PDFs. The existing `unread-attachments` feature still
> explicitly permits forwarding unread files for the listed data classes; a
> policy with no active detectors also leaves attachments unread. `cover-images`
> does not override either behavior. The `max-pages` and `ocr-every-page`
> settings do not enable PDF inspection while the bundled parser is disabled.
> The PDF design below records the intended behavior once inspection can be
> restored safely.

Attachment blocks with conflicting payload fields are refused before dispatch.
For a covered image, Fennas replaces the exact field it inspected, according
to the block type, and preserves adjacent fields such as image detail.

Date: 2026-12-08 · Status: Accepted, amended 2026-12-09, amends [ADR 0008](0008-harden-the-request-path.md), [ADR 0012](0012-redact-personal-data.md) and [ADR 0036](0036-check-every-string-in-a-request.md)

## Context

ADR 0036 made redaction and refusal check every string in a request, with
one exception it named as the next record's work: inline bytes. An image
sent as a `data:` URL or a `base64` source, and a PDF sent as `file_data` or
a `base64` document, reach the provider unread. A screenshot of a terminal
with an API key in it, or a scanned form with a card number, passes a policy
that refuses secrets and redacts cards.

What there is to read is small:

- **Images:** JPEG, PNG, GIF and WebP on both APIs. Neither accepts HEIC.
  Anthropic uses only the first frame of an animated GIF.
- **Documents:** a PDF and nothing else. OpenAI Chat Completions accepts only
  `application/pdf` as a file. Anthropic takes a PDF or plain text in a
  `document` block, and plain text is already redacted.
- **Only inline bytes pass through Fennas.** An image by URL, a document by
  URL and a provider file ID are fetched by the provider. They are already
  gated by `remote-images`, `remote-documents` and `provider-files`
  (ADR 0008).

Three facts shape the decision:

- **The model sees a PDF's pages as images,** not only its text. Anthropic:
  "each page is processed as an image"; OpenAI: "the API extracts both text
  and page images". Redacting a PDF's text layer does not hide a value from
  the model.
- **A PDF's text layer cannot be trusted in either direction.** Text can be
  extracted but not shown (white on white, render mode 3, covered by an
  image), and shown but not extracted (a scanned page, a font without a
  Unicode map, text drawn as an image). A study of 16 PDF stacks and 7 LLM
  services found that "every evaluated service exposes at least one gap"
  (arXiv 2606.15020).
- **Reading text out of pixels takes seconds.** OCR costs roughly 0.1 to
  2 seconds per image on one CPU core; Tesseract's own benchmark reads one
  test image in 2.12 seconds with its fast data (tessdoc Benchmarks). That is
  ten times `fennas.max-scan-time`, which is 200 ms.

Comparable gateways mostly skip images and PDFs, usually without saying so.
LiteLLM's Bedrock guardrail refuses what it cannot scan. Only data-loss
products (Google Sensitive Data Protection, Presidio's image redactor,
Private AI) read text in images and cover it with boxes, and none of them
changes a PDF in place except by turning its pages into images.

## Amended on 2026-12-09: what the proof measured

Before building, the engines were run on the machines and in the image
Fennas ships, against 20 screenshots of mock-ups of ordinary apps (9 phone, 11
desktop) holding 40 made-up values, 3 pages made to look scanned holding 8,
and three PDFs. The values were 10 email addresses, 10 card numbers, 10 API
keys, 5 phone numbers and 5 IBANs. The numbers below come from that run, on
2026-12-08 and 2026-12-09, on a laptop with an Intel i7-8565U, one thread per
read.

Two measures are used, because the two kinds of detector need different
things:

- **Fired:** a detector of the value's kind fired on the image near the
  value. That is all a `refuse` detector needs: the request is refused.
- **Covered:** every word that holds part of the value is under a box. That
  is what a `redact` detector needs: a value with one word left out of its
  box is partly visible.

| What | Measured |
|---|---|
| Values found exactly as written, Tesseract modes 3, 6 and 11 | 26, 27 and 26 of 40; API keys 0, 1 and 0 of 10 |
| Fired, no tolerance step | mode 3: 33 of 40; mode 6: 36; mode 11: 32; PaddleOCR (PP-OCRv5 through RapidOCR): 35 |
| **Covered, mode 3, no tolerance step** | screenshots 29 covered, 4 partly, 7 missed; scans 6, 0, 2 |
| **Covered, mode 3, with the tolerance step** | **screenshots 35 covered, 2 partly, 3 missed; scans 7, 0, 1.** By kind: email 9/1/0, card 9/0/1, key 7/1/2, phone 5/0/0, IBAN 5/0/0 |
| Covered, mode 6 with the step; modes 3 and 6 together | 36/3/1 and 8/0/0; 37/2/1 and 8/0/0 |
| Key images refused (fired), mode 3 with the step | 6 of the 7 screenshots holding a key |
| False detections | one, in every mode, with or without the step: a phone number inside a misread card |
| Time per screenshot, median, one thread | Tesseract 0.74 to 0.87 s; PaddleOCR 4.4 to 7.2 s, 6 to 10 times slower |
| Why values were missed | the slashed zero of monospace fonts read as `@`; `0`/`O` and `1`/`l`/`I` swaps inside keys; keys and phone numbers wrapped across lines; spaces read into a key or an email; one wrong letter case in a key prefix (`Alza` for `AIza`) |
| Tesseract's deadline, 5,000 × 5,000 noise, 100 ms deadline | not a bound: 33 to 41 s in mode 3, 145 s in mode 6. Layout analysis does not check it |
| **The same noise shrunk to 2,576 px** | **mode 3: 5.4 to 5.9 s with the deadline, 3.9 to 6.8 s without; mode 6: 15.5 to 21.0 s with it, 123 to 136 s without;** mode 11: 3.3 to 6.1 s and 23 to 31 s. Real screenshots: 0.2 to 0.6 s with the deadline, 2 to 4 s without, in every mode |
| Memory, whole process, one read | 171 MB (a 2880 × 1800 screenshot), 193 MB (a scanned A4 page), 296 MB (a PDF page rendered at 300 DPI) |
| Labels, read back by Tesseract after the shrink a provider applies | white on black: 2 of 4 sizes; **black on white with a thin black border: 3 of 4**. PaddleOCR read all eight |
| The image, amd64, `--read-only --tmpfs /tmp` | the engine **failed to load**: Docker mounts that `/tmp` `noexec`, and libraries unpacked there cannot be mapped ("failed to map segment from shared object"). It loaded with `--tmpfs /tmp:exec` or a writable root. arm64 passed only because emulation did not enforce `noexec` |
| The jar | the engine loads from the Spring Boot jar as built, with no special packaging |

What was partly covered or missed in mode 3 with the step: `ines.
moreau@example.org` leaves `ines.` outside the box; a Slack key wrapped across
lines leaves its last two characters; an `sk-proj` key wrapped across lines
with its zeros read as `@` is missed, and so is a `fen_` key with one zero read
as `@`; a card whose digits Tesseract did not read at all is missed; one
scanned email read with a space after the `@` is missed. No tolerance rule is
added for these: the rules are not tuned further on this set.

### What changes

1. **Tesseract stays, in page-segmentation mode 3.** It is Tesseract's
   default ("fully automatic page segmentation"). With the tolerance step it
   covers 35 of 40 screenshot values; mode 6 covers 36, one value more on the
   set the rules were tuned on. Mode 6 costs far more on a hostile image:
   15.5 to 21.0 s at the capped size even with the deadline, against 5.4 to
   5.9 s for mode 3. Mode 6 is not run at all. The mode is fixed in the code,
   not a setting. If the held-out measurement below is too low, a second pass
   in another mode is a later decision, and only with a bound on its time.
   PaddleOCR is not taken: it fired on 35 of 40, at 6 to 10 times the time,
   with detection and decoding code Fennas would have to write.
2. **A tolerance step on text read from pixels.** The reader passes on its
   reading of an image as several candidate texts, and the detectors run on
   each. The candidates undo the misreadings measured above, and nothing else:
   - **look-alikes in a run of digits:** in a run of words made of digits,
     `+` and `-`, at least 8 characters long, with one to three of
     `@ O o Q D l I | i S B Z`, those characters are read as the digits they
     resemble; and `0` after a letter in an IBAN's bank code is read as `O`;
   - **broken lines:** line breaks removed, and line breaks read as spaces;
   - **spaces inside a key:** up to two single spaces removed inside a key,
     after a key prefix Fennas knows;
   - **a key prefix misread:** one `l`/`I` swap, or the wrong case of its
     first letter, in a known key prefix.

   A value found in any candidate is handled like a value found in the text
   as read: refused, or covered by a box over the words it came from, with
   the placeholder the same value gets anywhere else in the request.
   **Typed text is never changed:** not a message, not a PDF's text layer,
   not its form fields or metadata. Only words read from pixels are.

   Amendment, 2026-12-14: the reader also tries one reading without a space
   where OCR split an email at punctuation or a known key prefix at its
   separator. The two word boxes must be on the same page and line, overlap
   vertically, and be separated horizontally by at most half the taller
   box's height. The original reading stays available. Matching still uses
   the configured detectors, and covers use both original boxes. This can
   include neighboring text if its punctuation and spacing look like part
   of the identifier; it cannot recover characters OCR did not read.

   In mode 3 the step raises covered values from 29 to 35 of 40 and scans
   from 6 to 7 of 8, and refused key images from 5 to 6 of 7. The risk of
   each part, as the proof reports it (none caused a false detection in its
   23 images):
   - look-alikes can turn a part or order number such as `5O8-1l22-4B90`
     into digits that match a phone number or pass the card check, about one
     time in ten; those are `redact` detectors, so the cost is a box, not a
     refusal;
   - joining lines can fuse the end of one line of digits with the start of
     the next into a run that passes the card check, about one time in ten;
     also a box, not a refusal;
   - removing spaces after a key prefix could join a prefix and following
     words into something a key rule accepts; it needs a real prefix
     followed by 16 or more key characters, which ordinary text rarely has;
   - repairing a prefix needs a long run of key characters after it.
3. **The numbers above were tuned on the images they were measured on.**
   Before release, a second set of at least 30 screenshots and 5 scans that
   the tolerance step has never seen, made by someone who has not read its
   rules, is measured once, in mode 3, with both measures. That rate, not the
   one above, is published in the docs. Below 90 % covered, the owner decides
   whether to release with the published rate or to hold; the rules are not
   tuned on that set.
4. **OCR runs at the size the model will see:** at most 2,576 pixels on the
   long edge, the size Anthropic's newest models shrink an image to. An
   image is still decoded as before (an image over 5,152 pixels at half size
   or less), then shrunk for OCR; the boxes found are scaled back and drawn
   on the decoded image, which is what is sent. A PDF page is rendered for
   OCR at up to 300 DPI, lower if its long side would exceed 2,576 pixels
   (about 220 DPI for A4). The size, not the deadline, bounds a read: **in
   mode 3, about 6 seconds for the worst image measured** (noise at the
   capped size: 3.9 to 6.8 s), under 1 s for a typical screenshot. The
   deadline is still passed to Tesseract, because it does cut real
   screenshots short.
5. **A read past the time limit is answered, not stopped.** A call into
   Tesseract cannot be interrupted. When `fennas.attachments.max-read-time`
   passes, the request is answered with `redaction_timeout` at once; the
   reader stays busy until Tesseract returns from the image it is on, then
   reads nothing more for that request. The six-second observation above
   is a measurement, not a bound on how long a native call can hold a reader.
6. **One tenant holds at most half the readers,** and at least one. A
   request that would take a reader beyond that gets the same `503`
   `reader_busy` as a full pool, and the busy metric is tagged with the
   tenant. A reader counts against its tenant until it is actually free,
   including after a timeout. So a tenant sending images Tesseract chokes on
   slows itself, not the others. On a gateway with one reader, the one
   tenant can still hold it; `fennas.attachments.threads` raises that.
7. **The image carries its OCR engine unpacked.** The Linux libraries of both
   architectures and the English data are placed in the image under
   `/app/native`, on the classpath, and loaded from there; nothing is
   unpacked at startup. The image therefore runs with a read-only root and a
   `noexec` `/tmp`, which is how the deploy guide will run it. The jar still
   unpacks its libraries, into JavaCPP's cache folder (`~/.javacpp/cache`,
   else the temp folder); where that folder does not allow running code,
   Fennas does not start, and says which folder and how to choose another.
8. **Labels are black text on a white box with a thin black border.**
   Tesseract read that at 3 of 4 sizes, against 2 of 4 for white on black. A
   box too small for a legible label stays solid black. Tesseract is only a
   stand-in for a vision model, so before release ten labelled images are
   sent to the cheapest vision model of each provider, with the owner's key
   and consent, asking what the labels say. Every label must be read with
   the right kind and number; the cost is a few cents.

### What stays

- The engines (PDFBox, Tesseract through JavaCPP, TwelveMonkeys for WebP),
  the module, the seam, what is read, the caps, the refusals and their
  statuses, the pool, `reader_busy`, the cache, the switch, the settings and
  the audit trail are as decided on 2026-12-08.
- **`fennas.attachments.max-read-time` stays 30 s.** A request's files are
  read one after another on one reader. Thirty seconds holds about 35
  ordinary screenshots (0.87 s each), a 20-page scanned PDF (23.4 s at
  300 DPI, less at about 220), or five worst-case images (about 6 s each);
  a shorter limit would refuse ordinary scanned PDFs on slower machines.
  The request deadline does not bound total worker occupancy.

### Consequences of the amendment

- **Reading images is best effort.** Fennas covers most values a person can
  read in a screenshot, not all, and says how many in its docs, from a set it
  was not tuned on. On the tuning set, in mode 3, 35 of 40 were fully covered,
  2 had one word left visible, and 3 were missed.
- **A `refuse` detector does better than that,** because it only needs to
  fire: 6 of 7 key screenshots were refused.
- **More values are covered than are strictly there.** A run of digits that
  only looks like a card number after the look-alikes are read as digits
  gets a box. That is the price of finding the misread ones.
- **A hostile tenant slows only itself,** within half the readers.
- **The image does not need a writable `/tmp` for the engine,** only for what
  Spring Boot writes there.
- **Memory per read is higher than the record said** before the size cap:
  the whole process used 171 to 296 MB with one read at work. The deploy
  guide gives the figure per reader, measured before release.

## Decision

### What is read

**Inline images and PDFs are read, and what is in them is checked like any
other string of the request.**

- **Images:** an OpenAI `image_url` part whose `url` is a `data:` URL, and an
  Anthropic `image` block with a `base64` source, wherever the walk of
  ADR 0036 meets them: messages, tool results and content documents. JPEG,
  PNG, GIF (the first frame) and WebP are read. Any other media type is
  refused.
- **PDFs:** an OpenAI `file` part's `file_data`, and an Anthropic `document`
  block with a `base64` source.
- **Not read:** URLs and provider file IDs, as today.

**A PDF is read twice over,** because the model sees both its text and its
pages:

- **always:** the text layer with the position of every word; the text of
  every image drawn on a page, by OCR; and the document's other text: its
  information dictionary, bookmark titles, annotation contents and form field
  values;
- **where the text layer cannot be trusted:** the whole page, rendered and
  read by OCR. That is a page that yields fewer than 10 characters, or more
  than 10 characters with no Unicode value. Apache Tika uses the same rule
  for its `auto` strategy;
- **every page, when `fennas.attachments.ocr-every-page` is set.** This
  strict mode also finds text drawn as shapes and text behind a font that
  maps its letters to the wrong characters. It is off by default because it
  costs one to three seconds a page.

### How it is read

- **In the gateway's process,** with existing open-source engines:
  - **Apache PDFBox 3.0** (Apache-2.0) for a PDF's text, glyph positions,
    pages and images, and to write a new PDF;
  - **Tesseract 5.5** (Apache-2.0) through the Bytedeco JavaCPP presets
    (Apache-2.0), with Leptonica (BSD-2-Clause), for OCR. Tesseract's English
    data (Apache-2.0) is included;
    Amended on 2026-12-09: in page-segmentation mode 3, with a tolerance
    step on what it reads, at most 2,576 pixels on the long edge (see the
    amendment above);
  - **TwelveMonkeys ImageIO** (BSD-3-Clause) to decode WebP, which the JDK
    cannot.
- **Images are decoded in Java** and handed to Tesseract as pixels, so the
  native image decoders never parse a file from a request.
- **A new module, `fennas-attachments`,** holds the engines. `fennas-core`
  and `fennas-providers` do not depend on it, so core stays on the JDK alone
  and providers on core and Jackson (ADR 0002). Core gains a small interface
  that the module implements and Java's `ServiceLoader` finds; the starter
  calls it. The server ships the module. The jar carries the engines for
  Linux (amd64 and arm64), macOS (Intel and Apple) and Windows, so it runs on
  any of them; the image carries only the Linux ones. An application that
  embeds the starter adds the module as one more dependency. Without it, the
  application's inline images and PDFs are refused, and the refusal says how
  to add it.
- **Only English data ships.** Another single language can be supplied by
  the operator in `fennas.attachments.language-data`. While the reader bundles
  Tesseract 5.5.3, it rejects configured combinations and model packs that
  load secondary languages before performing OCR. It never silently switches
  a multilingual deployment to English.
- **The gateway reads its own test image at startup.** If the engine does not
  load or reads it wrong, Fennas does not start, and says why.
- Amended on 2026-12-09: the image carries the engine unpacked under
  `/app/native` and loads it from there; only the jar unpacks it, into
  JavaCPP's cache folder, and stops at startup with the folder's name if
  that folder does not allow running code.

### What a match does

The rule of ADR 0036 holds: where Fennas can rewrite safely, a match is
redacted or refused as the policy says; where it cannot, any match refuses.

- **A `refuse` detector refuses,** in an image or a PDF, with `403`
  `policy_denied`. The message names the part and the detector, never the
  value: "This request contains a secret such as an API key or private key
  in the image at 'messages[2].content[1]', which this policy refuses for
  data class 'internal'".
- **A `redact` detector,** in three steps. The first two are released
  together, because refusing alone would refuse every screenshot that holds
  an email address. Re-drawn PDFs follow:
  1. **Refuse.** Images and PDFs are fixed, like a tool name: "This request
     contains an email address in the PDF at 'messages[0].content[1]', where
     Fennas cannot replace it, so this policy refuses it for data class
     'internal'".
  2. **Images get labelled boxes.** Each value is covered with a black box
     that carries its placeholder, such as `[EMAIL_1]`, in white. The
     placeholder is the one the same value gets in text, numbered by first
     appearance in the walk, and the answer is restored as for text. A box
     too small for a label that stays legible after the provider shrinks the
     image is drawn plain; the value is still replaced and counted.
     Amended on 2026-12-09: black text on a white box with a thin black
     border; a box too small for its label stays solid black.
     The image renderer may extend a cover by one pixel above or below
     when neighboring OCR words leave room. It fits and positions the
     placeholder using the original first box, not the extended mask.
     This does not require another OCR pass or change the value used for
     restoring the placeholder. Continuation boxes remain solid black.
  3. **PDFs are re-drawn.** Only the pages that hold a value are re-drawn:
     each is sent as an image of the page, at 1,568 pixels on its long side,
     with labelled boxes over the values. The other pages are kept as they
     are, with their text. The new PDF drops the document's information
     dictionary, metadata, bookmarks, attachments, scripts and form, and the
     annotations of every page.
- **A rewritten image** goes out as PNG, or as JPEG when a JPEG came in, with
  its metadata dropped. A WebP or GIF becomes a PNG, and the media type or
  the `data:` URL's prefix says so. The same image with the same values is
  drawn to the same bytes every time, so prompt caching keeps working.
- **Text in an image is not joined with the text around it.** An image ends a
  run of text parts, as ADR 0036 says of any part that is not text. Inside an
  image, words are joined with spaces and lines with line breaks, so a card
  number printed in four groups is found.

### Failing closed

Fennas refuses what it cannot read, and says which part and why. It never
sends a file it was asked to read and did not.

| What | Status and code | Example message |
|---|---|---|
| A value a detector finds | `403` `policy_denied` | above |
| A file that is not what its media type says, cannot be decoded, is not valid base64, is protected by a password or has a media type Fennas does not read | `403` `policy_denied` | "Fennas cannot read the image at 'messages[0].content[1]': it is not a PNG, as its media type says, so this policy refuses it for data class 'internal'" |
| A file over a cap | `413` `request_too_large` | "The PDF at 'messages[0].content[1]' has 712 pages, more than the 100 Fennas reads" |
| Reading not finished in time | `500` `redaction_timeout` | "Fennas could not finish reading the PDF at 'messages[0].content[1]' within 30s, so it was not sent" |
| Every reader busy | `503` `reader_busy` | "Fennas is reading as many images and PDFs as it can at once; try again shortly" |
| No active reader in this gateway | `403` `policy_denied` | "This gateway cannot read the image at 'messages[0].content[1]' because no attachment reader is active, so this policy refuses it for data class 'internal'" |

- **Caps are checked before decoding.** An image's size is read from its
  header. An image over 64,000,000 pixels is refused: that is 8000 by 8000,
  the largest image Anthropic accepts, and OpenAI rejects an image of more
  than 30,000 patches of 32 pixels, about 31 million pixels. The same cap
  applies to every image inside a PDF. A PDF with more pages than
  `fennas.attachments.max-pages` (100 by default; Anthropic reads 100 pages
  with most models and 600 at most) is refused before any page is read.
- **Bytes have no cap of their own:** `fennas.max-request-size` (16 MB)
  already bounds them at about 12 MB of decoded data per request.
- **Large images are read at a bounded size.** An image longer than 5,152
  pixels on its long edge is decoded at half size or less, never below 2,576
  pixels, the size Anthropic's latest models shrink an image to. Memory per
  read stays bounded, and Fennas never reads less than the model sees. A
  rewritten image keeps the size it was read at.
  Amended on 2026-12-09: OCR runs on a copy at most 2,576 pixels on the
  long edge, and the boxes it finds are scaled back to the decoded image.
  A PDF page is rendered for OCR at 300 DPI or less, so that its long side
  is at most 2,576 pixels.
- **Reading has its own time limit,** `fennas.attachments.max-read-time`,
  30 seconds by default, for all the images and PDFs of one request together.
  `fennas.max-scan-time` keeps its meaning: it starts after the reading, and
  covers the detectors run on the text that was read.
- **A bounded pool reads.** `fennas.attachments.threads` readers, half the
  machine's processors by default, at least one. A request whose files need
  reading while every reader is busy gets `503` `reader_busy` at once. Nothing
  is queued, for the reasons in ADR 0015, as a provider's `concurrent` limit
  does in ADR 0016. Like `provider_busy`, it is not audited and is counted in
  the metric `fennas.attachments.busy`. The official OpenAI and Anthropic
  SDKs retry a `503`.
  Amended on 2026-12-09: one tenant holds at most half the readers, and at
  least one; beyond that it gets the same `503` `reader_busy`, and the
  metric is tagged with the tenant.
- **A read past its time limit is abandoned.** Tesseract stops at its own
  deadline, and the PDF reader checks the time between pages and images. A
  reader that does not stop keeps its place in the pool, so a hostile file can
  at worst make the gateway answer `reader_busy`, never take memory or threads
  without bound.
  Amended on 2026-12-09: Tesseract checks its deadline only between steps,
  and a call into it cannot be interrupted. The request is answered at the
  time limit; the reader stays busy until Tesseract returns from its
  current image. The size cap bounds input dimensions, not execution time.
- **What was read is remembered.** The text read from a file is kept in
  memory, keyed by the tenant and a SHA-256 of the file, for the last 1,024
  files and at most 500,000 words in all; a file of more than 50,000 words is
  not kept. The cache also caps retained text at 8,000,000 units total and
  1,000,000 per reading, counting UTF-16 code units in the words and all
  candidate parts, plus one unit per candidate and part. A larger reading
  still participates in the current scan but is not cached. Earlier images
  stay reusable until the cache evicts them.

### Opting in and bypassing inspection

- **The bundled reader is off by default in 0.2.0.** Once explicitly enabled,
  image OCR runs when the policy requires attachment inspection, even if
  `cover-images` is not allowed for the request's data class.
- **A policy can bypass inspection for named data classes** with the feature
  `unread-attachments`. For those classes, images and PDFs are sent unread,
  as in 0.2.0. The rule that a stricter class never protects less applies to
  it like any feature: a config that allows it for a stricter class a tenant
  can reach but not for the tenant's own does not load.

### Amended on 2026-12-14: opt in to covering images

Covering is a beta policy feature; it does not activate the reader or
change when detectors run. `cover-images` permits the gateway to redraw an
image after an enabled redaction detector finds a value. If it is absent for the
request's effective data class, Fennas refuses that request with
`policy_denied` rather than forward an image whose detected value was not
covered. It does not change text redaction or secret refusal. It does not
enable PDF rewriting: a PDF with a detected value still fails closed because
the current reader cannot safely cover a PDF.

`unread-attachments` remains a separate, explicit bypass: when allowed, the
attachment is not read, so this cover gate does not run. The rule that a
stricter class never gains a feature from a more permissive class applies to
`cover-images` as it does to all other features.

```yaml
policies:
  default:
    features:
      cover-images: [public, internal] # allow rewriting only for these classes
```

### Settings

Spring properties of the server and the starter, like `fennas.max-scan-time`.
A value out of range stops startup with a message that names it.

| Property | Default | Range |
|---|---|---|
| `fennas.attachments.enabled` | `false` | Experimental bundled image OCR; enable only on gateways restricted to trusted image sources. |
| `fennas.attachments.max-read-time` | `30s` | more than 0, at most `10m` |
| `fennas.attachments.threads` | half the processors, at least 1 | 1 to 256 |
| `fennas.attachments.max-pages` | `100` | 1 to 600 |
| `fennas.attachments.ocr-every-page` | `false` | |
| `fennas.attachments.languages` | `eng` | One language for the bundled reader. With Tesseract 5.5.3, combinations such as `eng+deu` and model packs that implicitly load additional languages are rejected at startup. |
| `fennas.attachments.language-data` | none: the English data that ships | a folder with one `.traineddata` file for each language |

### The audit trail

Nothing changes in the record or its versions.

- **Values replaced in images and PDFs are counted** under their detector, as
  values in text are.
- **`sentHmac` covers the body that was sent,** with the re-drawn images and
  PDFs, so the trail proves what left.
- **A refusal's message** is the decision's message, naming the part.
- **Whether a class reads attachments** follows from the config version the
  intent already records.
- **`reader_busy` is not recorded,** like `provider_busy` and `rate_limited`:
  no policy decision was made.

## Alternatives considered

- **Apache Tika in the process.** It adds an OCR strategy, but costs about
  10 MB more than PDFBox alone, including a mandatory BouncyCastle, and
  parses far more formats than the two Fennas needs. Its PDF text is PDFBox
  anyway, and its own security model says it "is not a security boundary".
  The one rule worth taking from it, when to OCR a page, is a few lines on
  PDFBox.
- **A sidecar, such as Tika server with OCR.** It isolates a crash best: one
  JVM per document, with time and memory limits. But it is a second container
  of about 600 MB on each architecture, and without it Fennas would refuse
  every image. One jar and one image is how Fennas is run.
- **PaddleOCR models on ONNX Runtime.** Likely more accurate on screenshots,
  but about 70 MB more, and no maintained Java pipeline exists, so the
  detection and decoding code would be ours. It is the fallback if
  Tesseract's recall on real screenshots proves too low when measured.
  Amended on 2026-12-09: measured, and not taken: it fired on 35 of 40
  values, against 33 for Tesseract's mode 3 before the tolerance step and
  35 covered after it, at 6 to 10 times the time.
- **Refusing only, and never rewriting.** Simple, and what LiteLLM's Bedrock
  path does. But a screenshot with an email address in it is ordinary, and a
  policy that redacts emails would refuse it. Rewriting images is what the
  owner chose, now as a beta opt-in through `cover-images`; without the opt-in,
  a detected value is refused. Refusing stays for PDFs until they are re-drawn.
- **Replacing a PDF with its redacted text.** Anthropic accepts a plain-text
  document, but OpenAI's chat endpoint accepts only PDFs, layout and figures
  are lost, and page-based citations would break. Re-drawing the pages keeps
  what the model sees.
- **Removing only the matched text inside a PDF.** PDFBox has no redaction
  API. Doing it right means splitting text operators through each font's
  encoding, and clearing annotations, forms, metadata, alternate text and
  earlier revisions, and covering images. A rendered page holds only what
  was drawn.
- **Tess4J.** It needs a system Tesseract library on Linux, which the
  distroless image does not have. The Bytedeco presets bundle the libraries
  for Linux on amd64 and arm64, macOS and Windows.
- **Black boxes without labels.** They hide the value, but the model cannot
  refer to it and the answer cannot be restored.
- **One switch per policy.** Every other choice a policy makes is per data
  class, and a feature is the existing way to loosen a protection for named
  classes.
- **Queueing reads when the pool is full.** A queue hides overload behind
  growing latency and needs its own bound. Refusing at once with a status
  the SDKs retry is what Fennas already does for a busy provider.
- Amended on 2026-12-09: **Tesseract's mode 6, one block of text.** It
  covered one value more than mode 3 on the tuning set (36 against 35 of
  40), but took 15.5 to 21.0 seconds on a noise image at the capped size
  even with a deadline, against about 6 for mode 3.

## Consequences

- **A refuse detector now reaches text in images and PDFs.** The promise of
  ADR 0012, "a refused value is found anywhere in the request", holds for
  inline files too, within the limits below.
- **Requests with images or PDFs take longer** when a policy scans them:
  about a second for a screenshot, and more for a scanned PDF. A
  conversation pays for each file once, not on every turn.
- **The jar and the image grow.** The jar grows by about 41 MB, with the
  engines for all five platforms and the English data; the image by about
  21 MB, with the Linux engines only (Maven Central sizes). Each reader can
  use up to about 150 MB of memory while it reads.
  Amended on 2026-12-09: the proof measured 171 to 296 MB for the whole
  process with one read at work; the deploy guide gives the figure per
  reader.
- **Native code runs in the gateway's process.** A crash in Tesseract or a
  hang in PDFBox affects the gateway. Decoding images in Java, the caps, the
  deadlines and the bounded pool constrain resource use but do not contain
  native crashes. A separate process remains possible later without
  changing the image.
- **Some requests that 0.2.0 sent are refused:** an image with a value of a
  `redact` detector when `cover-images` is not enabled, a PDF with a value of
  a `redact` detector until PDFs are re-drawn, an image or PDF with a value of
  a `refuse` detector, one Fennas cannot read, or one over a cap. Each message
  names the part and why. The changelog says so as a change in behaviour.
- **A gateway without an active reader** refuses any inline image or PDF
  that requires inspection and reports that no attachment reader is active.
- **The provider sees a re-drawn page as an image only.** Its text layer is
  gone, so the model reads that page from pixels. The pages that held no
  value keep theirs.
- **The image must be able to write to `/tmp`.** The native libraries and the
  language data are unpacked there at startup. A read-only root file system
  needs a writable `/tmp` mounted.
  Amended on 2026-12-09: no longer for the engine, which the image carries
  unpacked; the jar unpacks it into JavaCPP's cache folder.

### The limits that remain

- **Handwriting, low contrast and very small text** may be missed. OCR is
  not exact, and a value read with one wrong character is not found.
  Amended on 2026-12-09: the tolerance step finds a value read with the
  common misreadings measured (look-alike digits, broken lines, spaces in
  a key, a misread key prefix); others are still missed, and a value can be
  partly covered, one word of it left visible. Reading images is best
  effort, and the docs publish the rate measured on a set the rules were
  not tuned on.
- **A value split across two images,** or between an image and the text
  around it, is not found.
- **Text drawn as shapes in a PDF,** and text behind a font that maps its
  letters to the wrong characters, are read only with `ocr-every-page`.
- **QR codes and barcodes** are not decoded.
- **Files attached inside a PDF** are not read. A PDF that is re-drawn drops
  them; one with nothing found is sent as it came.
- **Video and audio parts** are refused by the review, as today.
- **URLs and provider file IDs** are not fetched, as today.
- **Numbers, thinking blocks and values split across messages** stay as
  ADR 0036 says.
