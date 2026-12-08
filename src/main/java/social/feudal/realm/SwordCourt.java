package social.feudal.realm;

import java.sql.SQLException;
import java.util.*;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

final class SwordCourt implements Listener {
    final RealmService realm;
    final RealmStore s;
    SwordCourt(RealmService realm){
        this.realm=realm;s=realm.store;Bukkit.getPluginManager().registerEvents(this,realm.plugin);
    }
    int representative(String account)throws SQLException{
        var book=realm.families.book;int f=book.family(account),id=book.rep(f);
        require(book.named(f) && id>0 && book.person(id).alive(),"两人须先登记姓名并选定当代代表");
        return id;
    }
    void prepare(Player p,String recipient,String[] a)throws SQLException{
        String issuer=p.getUniqueId().toString();
        require(!issuer.equals(recipient),"不能以授剑礼把采邑授予本人");
        var t=realm.charters.law.acts(a[1],issuer);
        s.update("INSERT OR REPLACE INTO sword_draft VALUES(?,?,?,?,?,?)",issuer,representative(issuer),recipient,
                representative(recipient),t.id(),String.join("\n",a));
        boolean church = a.length > 2 && Charters.isEcclesiasticalRank(a[2]);
        show(p,church ? "待行权杖授职礼（Zepterlehen）" : "待行授剑授旗礼（Fahnenlehen）",
                List.of(text("草案尚未生效。双方到"+t.name()+"治所区块 "+t.x()+"，"+t.z()+"，授予人主手"
                        + (church ? "持金权杖（烈焰棒）或佩剑" : "持佩剑") + "右键受封玩家肩部完成册封。"),
                text("铁剑十年 · 金剑二十年 · 钻石剑/金权杖为受任终身 · 下界合金剑永久。仪式保留信物。")),
                List.of(),List.of(command("经营簿","realm journal")),1);
    }
    @EventHandler(priority=EventPriority.NORMAL,ignoreCancelled=true) public void touch(PlayerInteractEntityEvent event){
        if(event.getHand()!=EquipmentSlot.HAND || !(event.getRightClicked() instanceof Player recipient))return;
        Player p=event.getPlayer();var material=p.getInventory().getItemInMainHand().getType();
        if(!material.name().endsWith("_SWORD") && material != Material.BLAZE_ROD)return;
        String actor=p.getUniqueId().toString(),target=recipient.getUniqueId().toString();
        try{
            String args=s.value("SELECT args FROM sword_draft WHERE issuer=?",actor);
            if(args==null)return;
            event.setCancelled(true);realm.inWorld(p);
            var a=args.split("\n",-1);var sword=FiefTerms.Sword.from(material.name());
            if (material == Material.BLAZE_ROD && a.length > 2 && !Charters.isEcclesiasticalRank(a[2])) {
                throw new IllegalArgumentException("金权杖（Zepter）专用于册授主教亲王与修院亲王，世俗诸侯请行按剑礼");
            }
            var parent=s.title(a[1]);
            require(atSeat(p,parent) && atSeat(recipient,parent) && p.getLocation().distanceSquared(recipient.getLocation())<=36,"双方须同在授予人治所，六格以内");
            require(!p.isDead() && !recipient.isDead(),"双方须本人到场");
            require(s.number("SELECT count(*) FROM sword_draft WHERE issuer=? AND signer=? AND recipient=? AND person=?",
                    actor,representative(actor),target,representative(target))==1,"请核对受封人，换代后须重新拟契");
            realm.families.checkPublicAct(p,a[0],a);
            realm.fealty.ledger.requireSworn(parent.id());
            s.atomic(()->{
                String id=realm.charters.issue(actor,target,a);
                realm.council.succession.sync();
                FiefTerms.issue(s,id,representative(target),sword,realm.families.book.season());
                if (material == Material.BLAZE_ROD && realm.estates != null) {
                    String polity = "crown".equals(parent.id()) ? "crown" : s.politics.nation(parent.id());
                    if (polity != null) realm.estates.adjustSatisfaction(polity, EstatesLedger.Estate.CLERGY, 10);
                }
                s.update("DELETE FROM sword_draft WHERE issuer=?",actor);
                return null;
            });
            p.swingMainHand();realm.changed();realm.clearPreview(p);
            String id=a[3];
            for(var viewer:List.of(p,recipient))details(viewer,id);
        }catch(IllegalArgumentException e){p.sendMessage(e.getMessage());}
        catch(SQLException e){realm.plugin.getLogger().log(Level.SEVERE,"授剑礼写入失败",e);p.sendMessage("封契写入失败，请重新核对草案");}
    }
    void notifyDue(Player p)throws SQLException{
        String actor=p.getUniqueId().toString();
        for(String id:realm.diplomacy.column("""
                SELECT f.title FROM fief_term f JOIN title v ON v.id=f.title JOIN title l ON l.id=v.parent
                WHERE f.state='应还' AND (v.seal=? OR l.lawful=?)""",actor,actor)){
            if(s.update("INSERT OR IGNORE INTO fief_notice VALUES(?,?,?)",id,actor,realm.families.book.rep(realm.families.book.family(actor)))==0)continue;
            p.sendMessage(net.kyori.adventure.text.Component.text("采邑已届归期 · "+s.title(id).name()+"　点击查阅封契")
                    .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand("/realm fief "+id)));
        }
    }
    private boolean atSeat(Player p,RealmStore.Title seat){
        return p.getWorld()==realm.world && p.getLocation().getBlockX()>>4==seat.x() && p.getLocation().getBlockZ()>>4==seat.z();
    }
    void answer(Player p,String id,boolean handBack)throws SQLException{
        require(atSeat(p,s.title(id)),"请到采邑本领治所交印或答复");
        String actor=p.getUniqueId().toString();
        if(handBack && realm.families.book.delegated(actor,id,"交印"))actor=s.title(id).seal();
        FiefTerms.answer(s,id,actor,handBack);realm.changed();details(p,id);
    }
    void details(Player p,String id)throws SQLException{
        var t=s.title(id);String status=s.value("SELECT state FROM fief_term WHERE title=?",id);
        require(status!=null,"本领没有持剑封契");
        String actor=p.getUniqueId().toString();
        if(t.parent()==null){
            show(p,"旧采邑封契 · "+t.name(),List.of(text(FiefTerms.describe(s,id)),text("独立和约已经生效。")),List.of(),List.of(command("经营簿","realm journal")),1);return;
        }
        var lord=s.title(t.parent());
        var buttons=new ArrayList<io.papermc.paper.registry.data.dialog.ActionButton>();
        if(FiefTerms.due(status)){
            if(t.seal().equals(actor) || t.seal().equals(Succession.VACANT) && lord.lawful().equals(actor) || realm.families.book.delegated(actor,id,"交印"))
                buttons.add(command("交还采邑","realm fiefreturn "+id));
            if(t.seal().equals(actor) && !actor.equals(lord.lawful()) && status.equals("应还"))
                buttons.add(command("拒还并举叛旗","realm fiefrefuse "+id));
        }
        buttons.add(command("经营簿","realm journal"));
        show(p,"采邑封契 · "+t.name(),List.of(text(FiefTerms.describe(s,id)),text("直属封君　"+lord.name()+"　法定任命　"+realm.display(t.lawful())+"　实际持印　"+realm.display(t.seal())),
                text("采邑治所区块 "+t.x()+"，"+t.z()+"。到期后，封君有权收回，原持印人继续掌领。到治所交还或明确拒还；拒还构成叛乱。")),List.of(),buttons,2);
    }
}
