"""DDInter: drug-drug interaction pairs with a severity (Major, Moderate, Minor).

Licence: Creative Commons Attribution-NonCommercial-ShareAlike 4.0 (CC BY-NC-SA 4.0). It may be used only for
non-commercial purposes, with credit, and anything made from the data must be shared under the same licence.
Before any commercial use, replace this data or get a licence from its authors. See catalogue/ddinter/SOURCE.md
and docs/licence-register.md.

Credit to show wherever the data appears: CREDIT below, with links to URL and LICENCE_URL.
"""

NAME = "DDInter"
CREDIT = ("DDInter, Computational Biology & Drug Design Group, Central South University "
          "(Xiong G. et al., Nucleic Acids Research 2022)")
LICENCE = "CC BY-NC-SA 4.0 (non-commercial use only)"
URL = "https://ddinter.scbdd.com/"
LICENCE_URL = "https://creativecommons.org/licenses/by-nc-sa/4.0/"
# Minor pairs are not shown: they would worry people without a clear reason to act (same rule as checks.py).
SHOWN = ("Major", "Moderate")


def is_ddinter(source: str | None) -> bool:
    return (source or "").lower() == "ddinter"


def credit() -> dict:
    return {"name": NAME, "credit": CREDIT, "licence": LICENCE, "url": URL, "licence_url": LICENCE_URL}
