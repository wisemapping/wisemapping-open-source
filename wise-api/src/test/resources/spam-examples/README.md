# Spam detection examples

Labeled maps that `SpamDetectionExamplesTest` runs through spam detection with the shipped model.

Each folder is a label, a subtype defined in [`scripts/spam_prompt.md`](../../../../../scripts/spam_prompt.md), and the subtype decides the verdict:

- Spam: `business-listing`, `promo-pitch`, `disguised-backlink`, `brand-gambling`, `person-promo`, `adult-or-drugs`.
- Legitimate: `education`, `personal`, `business-work`, `resource-list`, `empty-or-template`.

Nearly all spam examples must be caught, and most of each spam subtype; at most 5% of the legitimate examples may be flagged, since the model makes a few mistakes by design. The HTML validator must accept every legitimate example. The test logs how each label was classified.

Each `example-NN.json` holds only `title`, `description` and `xml`.

## Adding an example

1. Take a map labeled with `confidence: high` from the spam review (see "Reviewing maps for SEO spam" in `CLAUDE.md`).
2. Anonymize it. Replace emails, phone numbers, social profile links, account or customer ids, names of private people (also inside business names and domains) and street addresses with fakes of the same shape (`info@example.com`, `555 0100`, `Alex Morgan`, `100 Example Street`). Remove author, dates and the map id, including the `name` attribute of `<map>`.
3. Save it as the next `example-NN.json` in its subtype folder.
4. Add `"<subtype>/example-NN": <original map id>` to `spam-review/test-examples.json`. That file never leaves the review folder, and `SpamModelTrainer` skips every map listed in it, so the model is never trained on an example.
