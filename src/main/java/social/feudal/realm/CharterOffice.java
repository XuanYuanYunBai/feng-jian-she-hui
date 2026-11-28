package social.feudal.realm;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import static social.feudal.ui.Menus.*;
import org.bukkit.command.CommandSender;
import static social.feudal.realm.RealmService.*;

final class CharterOffice {
    final Charters law;
    private final RealmService realm;
    CharterOffice(RealmService realm){this.realm=realm;law=new Charters(realm.store);}
    String grantee(String name)throws SQLException{
        if(name.matches("族人[0-9]{1,9}")){
            int id=Integer.parseInt(name.substring(2));var person=realm.families.book.person(id);
            RealmStore.require(person.alive() && person.age(realm.families.book.season())>=18,"受任族人须在世且成年");
            return realm.families.book.actorFor(id);
        }
        if(name.startsWith("npc-") && name.matches("npc-[\\p{L}0-9_-]{1,20}"))return name;
        return realm.actor(name);
    }
    private Charters.Bounds bounds(String[] a,int i){
        return new Charters.Bounds(Integer.parseInt(a[i]),Integer.parseInt(a[i+1]),Integer.parseInt(a[i+2]),Integer.parseInt(a[i+3]));
    }
    String issue(String actor,String person,String[] a)throws SQLException{
        switch(a[0]){
            case "grant" -> law.grant(actor,a[1],a[2],a[3],a[4],person,bounds(a,6),false);
            case "estate" -> law.estate(actor,a[1],a[2],a[3],a[4],person,realm.taxes.ledger.depot(a[6]));
            case "patent" -> law.patent(actor,a[1],a[2],a[3],a[4],person,bounds(a,6),String.join(" ",Arrays.copyOfRange(a,10,a.length)));
            default -> throw new IllegalArgumentException("无效封契");
        }
        return a[3];
    }
    void execute(CommandSender s,String[] a)throws SQLException{
        var p=player(s);realm.inWorld(p);String actor=p.getUniqueId().toString();
        if(a.length>1 && java.util.Set.of("grant","estate","patent").contains(a[0]))realm.fealty.ledger.requireSworn(a[1]);
        if(java.util.Set.of("grant","estate","patent").contains(a[0])){
            usage(switch(a[0]){case "grant"->a.length==10;case "estate"->a.length==7;default->a.length>=11;},"请从领地政务拟契");
            String person=grantee(a[5]);
            if(Succession.isPlayer(person) && !(a[0].equals("grant") && a[2].equals("流官"))){
                if(a[0].equals("grant"))law.grant(actor,a[1],a[2],a[3],a[4],person,bounds(a,6),true);
                if(a[0].equals("estate"))law.checkEstate(actor,a[1],a[2],a[3],realm.taxes.ledger.depot(a[6]));
                realm.rites.prepare(p,person,a);return;
            }
            issue(actor,person,a);
            realm.clearPreview(p);realm.council.succession.sync();realm.changed();p.sendMessage("已签发 · "+a[4]);return;
        }
        switch(a[0]){
            case "register" -> {
                usage(a.length==6,"register 君主头衔 西 北 东 南");var b=bounds(a,2);
                law.acts(a[1],actor);
                var sites=realm.diplomacy.column("SELECT id FROM manor WHERE owner=? AND (x >> 4) BETWEEN ? AND ? AND (z >> 4) BETWEEN ? AND ?",actor,b.west(),b.east(),b.north(),b.south());
                RealmStore.require(sites.size()==1,"请在选区先立庄，或在拟设庄宅办理 /realm frontier 庄园 头衔 西 北 东 南");
                realm.manors.run(p,new String[]{"frontier",sites.getFirst(),a[1],a[2],a[3],a[4],a[5]});
            }
            case "preview" -> {
                usage(a.length==10,a[0]+" 上级 公爵|伯爵|流官 新ID 领名 人名 西 北 东 南");
                var b=bounds(a,6);String person=grantee(a[5]);
                String result=law.grant(actor,a[1],a[2],a[3],a[4],person,b,true);
                s.sendMessage("预览 · "+result);
                realm.preview(p,b,a[2].equals("流官")?"合计 "+(law.areaHeld(person)+b.area())+"/256":"授予 "+b.area());
                String sign="realm grant "+String.join(" ",Arrays.copyOfRange(a,1,a.length));
                show(p,"核对授封",List.of(text(a[4]+" · "+a[2]+"　"+b.area()+" 区块　受领 "+realm.display(person)+"\n西北 "+b.west()+"，"+b.north()+"　东南 "+b.east()+"，"+b.south())),List.of(),
                    List.of(command("拟定封契",sign),command("返回","realm stewardship "+a[1])),1);
            }
            case "extend","estimate" -> {
                usage(a.length==6,a[0]+" 流官领ID 西 北 东 南");
                boolean preview=a[0].equals("estimate");
                var b=bounds(a,2);
                s.sendMessage((preview?"预览 · ":"追加完成 · ")+law.add(actor,a[1],b,preview));
                if(preview)realm.preview(p,b,"合计 "+(law.areaHeld(realm.store.title(a[1]).seal())+b.area())+"/256");
            }
            case "incomepreview" -> {
                usage(a.length==7,"incomepreview 上级 税仓 种类 代号 名称 人名");
                var d=realm.taxes.ledger.depot(a[2]);var t=law.acts(a[1],actor);
                law.checkEstate(actor,a[1],a[3],a[4],d);
                String person=grantee(a[6]);
                show(p,"核对收益封契",List.of(text(t.name()+" 将 "+d.name()+" 的"+a[3]+"收益授予 "+realm.display(person)+"。辖地与居民仍留本领。")),List.of(),
                    List.of(command("拟定收益封契","realm estate "+a[1]+" "+a[3]+" "+a[4]+" "+a[5]+" "+a[6]+" "+a[2]),command("返回","realm stewardship "+a[1])),1);
                return;
            }
            default -> throw new IllegalArgumentException("未知授封操作");
        }
        if(!a[0].equals("preview") && !a[0].equals("estimate")){
            realm.clearPreview(p);realm.council.succession.sync();realm.changed();
        }
    }
}
