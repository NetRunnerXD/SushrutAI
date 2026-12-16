# Common Drug Codes for India (CDCI): flat-file package

What it is: the Government of India's list of medicines sold in India, by brand, with every active ingredient,
strength and dose form. Published by the National Resource Centre for EHR Standards (NRCeS) at C-DAC, Pune, for the
Ministry of Health and Family Welfare. It is the data behind the ABDM Drug Registry.

- Release in this folder: June 2026 (rows updated up to 21 May 2026): 93,019 brands, 10,174 generics, 8,121 suppliers.
- Copied from the CDCI package as redistributed in github.com/ohcnetwork/cdci (`data/source/`, commit c6c800b),
  unchanged apart from gzip. Only the three masters the catalogue needs are kept.
- Licence: Creative Commons Attribution 4.0 (CC BY 4.0), see `License.txt`. The package may be redistributed, and
  products and services built on it, within India. SNOMED CT content in it is used under the SNOMED CT Affiliate
  Licence that the package extends to its users. Brand names belong to their owners. C-DAC does not warrant that the
  content is complete or current.
- Credit to show wherever the data appears: "Common Drug Codes for India (CDCI), © C-DAC / NRCeS, CC BY 4.0".

Newer releases come out every quarter or so on https://www.nrces.in/services/national-releases ("Get Common Drug
Codes for India (Flat Files Package)"). To update, unzip the new package's `BrandMaster.txt`, `GenericMaster.txt` and
`SupplierMaster.txt` here (plain or gzipped) and load them:

    cd services/api
    python -m app.pipelines.drugs cdci catalogue/cdci

The loader replaces earlier CDCI rows in place (keyed by SNOMED CT id) and leaves Jan Aushadhi rows alone.
