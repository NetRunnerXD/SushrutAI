# DDInter: drug-drug interaction pairs

What it is: pairs of medicines that interact, each with a severity (Major, Moderate, Minor or Unknown), from DDInter,
a database built by the Computational Biology & Drug Design Group at Central South University, China.

- Files: the eight `ddinter_downloads_code_{A,B,D,H,L,P,R,V}.csv` sheets from https://ddinter.scbdd.com/download/
  (one per ATC group), downloaded 16 Dec 2026 and gzipped, otherwise unchanged. 222,383 rows, 1,939 drug names.
- Citation: Xiong G, Yang Z, Yi J, et al. DDInter: an online drug–drug interaction database towards improving
  clinical decision-making and patient safety. Nucleic Acids Research 2022;50(D1):D1200–D1207.
- Licence: **Creative Commons Attribution-NonCommercial-ShareAlike 4.0 (CC BY-NC-SA 4.0)**,
  https://creativecommons.org/licenses/by-nc-sa/4.0/ (DDInter terms: https://ddinter.scbdd.com/terms/).
  - **Non-commercial use only.** Before SushrutAI is used commercially (paid plans, ads, a paying client), remove
    this data or get a licence from its authors. See `docs/licence-register.md`.
  - Credit DDInter wherever its data appears. The app shows the credit and the licence beside every pair it lists.
  - Share-alike: data derived from these files must be shared under the same licence.
- Only Major and Moderate pairs between two different medicines are shown to people; Minor and Unknown are kept
  but not shown, and a medicine's own combined salts are never compared with each other.

Load or refresh (replaces earlier DDInter rows):

    cd services/api
    python -m app.pipelines.drugs ddinter catalogue/ddinter

SHA-256 of the files as downloaded (before gzip):

```
a22ca451d2b755ca2331886f7e00540c86f555f9f55704a59a19c691251f52e0  ddinter_downloads_code_A.csv
76de5115a55587f0e822e1096b684fd3ddde058fbefcbb19896df58820ace130  ddinter_downloads_code_B.csv
c0627ec39965dbe27829e4934cd20d71eb079f4e373287678737bba9423a306a  ddinter_downloads_code_D.csv
f0f925f0ba1ee68c4668d3e7a6732719b34623b22a0f5d017f9090e59f63c88e  ddinter_downloads_code_H.csv
f54f4486cc00344f8c86508c31c2ca3fad6d1d37ec3af5bcf609b4bbda5507ef  ddinter_downloads_code_L.csv
83f8c0edb20d09ef29b8500b48f9623e208379525688ade9e70a7df2d8749d55  ddinter_downloads_code_P.csv
1c39c3d4a6e41659b7a988538d7f363867592abc6f41a815de8746f6e2150574  ddinter_downloads_code_R.csv
353973fb300453946aea95733e8fb52338e4b59426d2ce6ca318363d4f84f10a  ddinter_downloads_code_V.csv
```
