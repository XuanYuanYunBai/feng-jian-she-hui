package social.feudal.realm;

import java.sql.SQLException;
import static social.feudal.realm.RealmStore.require;

final class FiefTerms {
    enum Sword {
        IRON_SWORD("铁剑","十年"), GOLDEN_SWORD("金剑","二十年"),
        DIAMOND_SWORD("钻石剑","受封者终身"), NETHERITE_SWORD("下界合金剑","永久"),
        BLAZE_ROD("金权杖（Zepter）","教职受任终身");
        final String name,term;
        Sword(String name,String term){this.name=name;this.term=term;}
        static Sword from(String material){
            for(var sword:values())if(sword.name().equals(material))return sword;
            throw new IllegalArgumentException("仪式须用铁剑、金剑、钻石剑、下界合金剑或金权杖（烈焰棒）");
        }
    }
    static void schema(RealmStore s)throws SQLException{
        s.update("""
            CREATE TABLE IF NOT EXISTS fief_term(title TEXT PRIMARY KEY REFERENCES title(id),sword TEXT NOT NULL,
            recipient INTEGER NOT NULL, start INTEGER NOT NULL,until INTEGER,state TEXT NOT NULL DEFAULT '在封')""");
        s.update("""
            CREATE TABLE IF NOT EXISTS sword_draft(issuer TEXT PRIMARY KEY,signer INTEGER NOT NULL,recipient TEXT NOT NULL,
            person INTEGER NOT NULL,seat TEXT NOT NULL REFERENCES title(id),args TEXT NOT NULL)""");
        s.update("CREATE TABLE IF NOT EXISTS fief_notice(title TEXT REFERENCES fief_term(title),account TEXT,person INTEGER,PRIMARY KEY(title,account,person))");
        for(String event:new String[]{"INSERT","UPDATE"})s.update("""
            CREATE TRIGGER IF NOT EXISTS term_season_%s AFTER %s ON setting WHEN NEW.k='season' BEGIN
            UPDATE fief_term SET state='应还' WHERE state='在封' AND until<=CAST(NEW.v AS INTEGER); END""".formatted(event,event));
        s.update("""
            CREATE TRIGGER IF NOT EXISTS term_due AFTER UPDATE OF state ON fief_term WHEN NEW.state='应还' BEGIN
            UPDATE title SET lawful=(SELECT p.lawful FROM title p WHERE p.id=title.parent) WHERE id=NEW.title; END""");
        // Preserve the reversionary claim even when the prior personal seal is transferred during succession.
        s.update("""
            CREATE TRIGGER IF NOT EXISTS term_law AFTER UPDATE OF lawful,parent ON title BEGIN
            UPDATE title SET lawful=(SELECT p.lawful FROM title p WHERE p.id=title.parent)
            WHERE id=NEW.id AND EXISTS(SELECT 1 FROM fief_term WHERE title=NEW.id AND state IN ('应还','叛乱'))
            AND lawful<>(SELECT p.lawful FROM title p WHERE p.id=title.parent);
            UPDATE title SET lawful=(SELECT t.lawful FROM title t WHERE t.id=NEW.id)
            WHERE parent=NEW.id AND lawful<>(SELECT t.lawful FROM title t WHERE t.id=NEW.id)
            AND id IN (SELECT title FROM fief_term WHERE state IN ('应还','叛乱')); END""");
    }
    static void lifeTrigger(RealmStore s)throws SQLException{
        s.update("""
            CREATE TRIGGER IF NOT EXISTS term_death AFTER UPDATE OF death ON kin WHEN NEW.death IS NOT NULL BEGIN
            UPDATE fief_term SET state='应还' WHERE recipient=NEW.id AND sword IN ('DIAMOND_SWORD','BLAZE_ROD') AND state='在封'; END""");
    }
    static void issue(RealmStore s,String title,int person,Sword sword,int season)throws SQLException{
        Integer until=switch(sword){case IRON_SWORD->season+40;case GOLDEN_SWORD->season+80;default->null;};
        s.update("INSERT INTO fief_term(title,sword,recipient,start,until) VALUES(?,?,?,?,?)",title,sword.name(),person,season,until);
        s.update("UPDATE office SET hereditary=1 WHERE id=?",title);
    }
    static boolean due(String state){return "应还".equals(state)||"叛乱".equals(state);}
    static void answer(RealmStore s,String id,String actor,boolean handBack)throws SQLException{
        s.atomic(()->{
            String state=s.value("SELECT state FROM fief_term WHERE title=?",id);var t=s.title(id);
            require(due(state),"本契尚无待交还的采邑");
            var lord=s.title(t.parent());
            boolean vacant=t.seal().equals(Succession.VACANT);
            require(!vacant?t.seal().equals(actor):(handBack && lord.lawful().equals(actor)),"仅现持印人能答复，空印由法理封君接回");
            if(!handBack){
                require(state.equals("应还") && !t.seal().equals(lord.lawful()),"不能重复立案或对本人抗命");
                s.update("UPDATE fief_term SET state='叛乱' WHERE title=?",id);
            }else{
                require(!lord.lawful().equals(Succession.VACANT),"直属封君法定职位尚待补任");
                s.update("UPDATE fief_term SET state='已还' WHERE title=?",id);
                s.update("UPDATE land SET title=? WHERE title=?",lord.id(),id);
                s.update("DELETE FROM tax_right WHERE title=?",id);
                if(s.number("SELECT count(*) FROM nation WHERE id=?",id)>0){
                    s.update("UPDATE affiliation SET nation=? WHERE nation=?",s.politics.nation(lord.id()),id);
                    s.update("DELETE FROM member WHERE nation=?",id);
                }
                s.update("UPDATE title SET parent=? WHERE parent=?",lord.id(),id);
                s.update("UPDATE title SET lawful=?,seal=? WHERE id=?",lord.lawful(),lord.lawful(),id);
                s.update("UPDATE office SET hereditary=0,petition=0,heir=NULL WHERE id=?",id);
                if("crown".equals(lord.id()) && Charters.isBannerFiefRank(t.rank())
                        && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='withheld_banner_fief'")!=null){
                    int curSeason=s.number("SELECT v FROM setting WHERE k='season'");
                    s.update("INSERT INTO withheld_banner_fief(fief_name,rank,reverted_season) VALUES(?,?,?)",t.name(),t.rank(),curSeason);
                }
            }
            s.update("INSERT INTO instrument(title,period,event) VALUES(?,coalesce((SELECT v FROM setting WHERE k='period'),1),?)",
                    id,handBack?"依期归还采邑，原封契归档":"明确拒绝归还采邑，登记叛乱");
            return null;
        });
    }
    static String describe(RealmStore s,String id)throws SQLException{
        try(var q=s.sql("SELECT sword,start,until,state FROM fief_term WHERE title=?",id);var r=q.executeQuery()){
            if(!r.next())return null;
            var sword=Sword.from(r.getString(1));
            return sword.name+" · "+sword.term+"　授于第 "+r.getInt(2)+" 季"+
                (r.getObject(3)==null?"":"　到期第 "+r.getInt(3)+" 季")+"　"+r.getString(4);
        }
    }
}
