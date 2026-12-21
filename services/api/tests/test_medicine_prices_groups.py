"""The price list shows each medicine group once, whatever capitals the official list used."""


async def test_groups_are_not_repeated_by_capital_letters(client, guest):
    import re
    from pathlib import Path

    src = (Path(__file__).parents[1] / "app/routers/medicines.py").read_text(encoding="utf-8")
    path = re.search(r'@router\.get\("([^"]+)"[^\n]*\)\s*\nasync def price_list', src).group(1)
    r = (await client.get(path if path.startswith("/medicines") else f"/medicines{path}", params={"kind": "generics"}, headers=guest)).json()
    names = [g for g, _ in r["groups"]]
    assert len(names) == len({n.lower() for n in names})
