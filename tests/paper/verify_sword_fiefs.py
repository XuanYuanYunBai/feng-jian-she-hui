"""Verify the two-client 0.18.0 grant, refusal, return, death and registration save."""
import argparse
import sqlite3
from pathlib import Path


def verify(db):
    def row(query, *args):
        return db.execute(query, args).fetchone()

    assert row("""SELECT count(*) FROM clan_name c JOIN family f ON f.id=c.family
                  WHERE c.key IN ('河原','芦岸') AND f.name=c.key""") == (2,)
    assert row("SELECT count(*) FROM player_given WHERE key IN ('亨利','于格')") == (2,)
    assert row("SELECT count(*) FROM sword_draft") == (0,)
    assert row("SELECT until-start,state FROM fief_term WHERE title='reedfief'") == (40, "已还")
    assert [r[0] for r in db.execute("SELECT event FROM instrument WHERE title='reedfief' ORDER BY id")] == [
        "明确拒绝归还采邑，登记叛乱", "依期归还采邑，原封契归档"]
    # The same chunk was subsequently granted again by diamond sword.
    assert row("SELECT title FROM land WHERE x=-15 AND z=-16") == ("lifeplot",)
    assert row("""SELECT t.lawful=p.lawful FROM title t JOIN title p ON p.id=t.parent
                  WHERE t.id='lifeplot'""") == (1,)
    assert row("""SELECT f.state,k.death IS NOT NULL FROM fief_term f JOIN kin k ON k.id=f.recipient
                  WHERE f.title='lifeplot'""") == ("应还", 1)
    assert row("SELECT until,state FROM fief_term WHERE title='foreverplot'") == (None, "在封")
    assert row("SELECT until-start,state FROM fief_term WHERE title='goldplot'") == (80, "在封")
    assert not list(db.execute('PRAGMA foreign_key_check'))
    print("通过 · 两家分别立籍，四种佩剑授封，明确拒还与交还均有回执，身故后的封期符合契书")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("database", type=Path)
    args = parser.parse_args()
    with sqlite3.connect(args.database.resolve().as_uri() + "?mode=ro", uri=True) as db:
        verify(db)
