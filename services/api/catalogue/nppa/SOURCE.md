# NPPA ceiling prices

What: the ceiling price (the most any shop may charge per tablet, capsule, ml or vial, GST extra) of every scheduled
formulation under the Drugs (Prices Control) Order 2013, as revised by the annual WPI order effective 1 April 2026.

- `notifications.json`: the two Gazette notifications this table is read from (S.O. 1575(E), NLEM 2022, 767 rows;
  S.O. 1581(E), NLEM 2015 items still scheduled, 138 rows; both dated 25 March 2026), with each PDF's official address
  on nppa.gov.in and its SHA-256.
- `ceiling_prices.csv`: every row of both tables as printed (medicine, dose form and strength, unit, ceiling price),
  plus the salts, strengths and dose form read from them. Rows that cannot be read into a single salt and strength
  (vaccines, "as licensed" rows, kits) keep `usable=0` and a reason; they are not matched to medicines.

Licence: Gazette of India notifications may be reproduced (Copyright Act 1957, s.52(1)(q)). Credit: "NPPA ceiling
prices under DPCO 2013 (Gazette of India)".

Rebuild: download the PDFs named in `notifications.json` into this folder, check their SHA-256, then
`python -m app.pipelines.drugs nppa-parse` (needs `pdftotext` from poppler-utils). Load with
`python -m app.pipelines.drugs nppa`. The PDFs themselves are not kept in the repository.

The PDF copies used for this CSV (17 Dec 2026) came from a public mirror because nppa.gov.in could not be reached from
the build machine; their SHA-256 values are the ones recorded here and should be checked against the originals.
