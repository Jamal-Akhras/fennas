# ADR 0038: Read images and PDFs

Date: 2026-12-08 · Status: Accepted, amends [ADR 0008](0008-harden-the-request-path.md), [ADR 0012](0012-redact-personal-data.md) and [ADR 0036](0036-check-every-string-in-a-request.md)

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
- **Other languages** are data files: `fennas.attachments.languages` names
  them and `fennas.attachments.language-data` names the folder that holds
  them. Only English ships.
- **The gateway reads its own test image at startup.** If the engine does not
  load or reads it wrong, Fennas does not start, and says why.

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
| No reader in this gateway | `403` `policy_denied` | "This gateway cannot read the image at 'messages[0].content[1]' because the fennas-attachments module is not installed, so this policy refuses it for data class 'internal'. Add the module, or allow 'unread-attachments' for that class" |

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
- **A read past its time limit is abandoned.** Tesseract stops at its own
  deadline, and the PDF reader checks the time between pages and images. A
  reader that does not stop keeps its place in the pool, so a hostile file can
  at worst make the gateway answer `reader_busy`, never take memory or threads
  without bound.
- **What was read is remembered.** The text read from a file is kept in
  memory, keyed by the tenant and a SHA-256 of the file, for the last 1,024
  files. A conversation sends its earlier images again on every turn, and
  reads only the new ones.

### Switching it off

- **It is on by default.** It runs whenever a request is scanned, that is
  whenever the policy has a detector for the request's data class.
- **A policy can switch it off for named data classes** with a new feature,
  `unread-attachments`. For those classes, images and PDFs are sent unread,
  as in 0.2.0. The rule that a stricter class never protects less applies to
  it like any feature: a config that allows it for a stricter class a tenant
  can reach but not for the tenant's own does not load.

```yaml
policies:
  default:
    features:
      unread-attachments: [public]     # images and PDFs of public data are sent unread
```

### Settings

Spring properties of the server and the starter, like `fennas.max-scan-time`.
A value out of range stops startup with a message that names it.

| Property | Default | Range |
|---|---|---|
| `fennas.attachments.max-read-time` | `30s` | more than 0, at most `10m` |
| `fennas.attachments.threads` | half the processors, at least 1 | 1 to 256 |
| `fennas.attachments.max-pages` | `100` | 1 to 600 |
| `fennas.attachments.ocr-every-page` | `false` | |
| `fennas.attachments.languages` | `eng` | Tesseract names joined by `+`, such as `eng+deu` |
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
- **Refusing only, and never rewriting.** Simple, and what LiteLLM's Bedrock
  path does. But a screenshot with an email address in it is ordinary, and a
  policy that redacts emails would refuse it. Rewriting images is what the
  owner chose; refusing stays for PDFs until they are re-drawn.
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
- **Native code runs in the gateway's process.** A crash in Tesseract or a
  hang in PDFBox affects the gateway. Decoding images in Java, the caps, the
  deadlines and the bounded pool limit what a hostile file can do; a
  separate process remains possible later without changing the image.
- **Some requests that 0.2.0 sent are refused:** a PDF with a value of a
  `redact` detector until PDFs are re-drawn, an image or PDF with a value of
  a `refuse` detector, one Fennas cannot read, or one over a cap. Each
  message names the part and why. The changelog says so as a change in
  behaviour.
- **An application that embeds the starter without the module** gets its
  inline images and PDFs refused under a policy with detectors, with a
  message that says to add `fennas-attachments` or allow `unread-attachments`,
  and the changelog says so too.
- **The provider sees a re-drawn page as an image only.** Its text layer is
  gone, so the model reads that page from pixels. The pages that held no
  value keep theirs.
- **The image must be able to write to `/tmp`.** The native libraries and the
  language data are unpacked there at startup. A read-only root file system
  needs a writable `/tmp` mounted.

### The limits that remain

- **Handwriting, low contrast and very small text** may be missed. OCR is
  not exact, and a value read with one wrong character is not found.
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
