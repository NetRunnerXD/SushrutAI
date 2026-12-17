# Jan Aushadhi Product & MRP list

What: every product sold at Pradhan Mantri Bhartiya Janaushadhi Kendras, with its pack size and MRP, from the PMBI
(Department of Pharmaceuticals) list at https://janaushadhi.gov.in/product-portfolio/product-mrp-list.

- `product_mrp_list.json`: 2,453 products, as the site's list returned them on 16 Nov 2026 13:45 UTC
  (`{"source", "fetched_at", "reported_total", "rows": [{drugCode, genericName, unitSize, mrp, groupName, ...}]}`).

This copy came from a public mirror of the site's list because janaushadhi.gov.in could not be reached from the build
machine; refresh it from the site itself before relying on it. Load with
`python -m app.pipelines.drugs janaushadhi catalogue/janaushadhi/product_mrp_list.json`.

Prices are the government's published MRPs. Credit: "Jan Aushadhi Product & MRP List, PMBI (Department of
Pharmaceuticals)".
