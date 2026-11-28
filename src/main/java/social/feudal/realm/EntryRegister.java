package social.feudal.realm;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.*;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import java.sql.SQLException;
import java.util.*;
import static social.feudal.ui.Menus.text;

/** The first identity is chosen before the world or even its imperial register needs to be open. */
final class EntryRegister implements Listener {
    private final FamilyOffice office;
    private final Set<UUID> waiting=new HashSet<>();
    EntryRegister(FamilyOffice office){
        this.office=office;
        Bukkit.getPluginManager().registerEvents(this,office.realm.plugin);
        for(Player p:Bukkit.getOnlinePlayers())enter(p);
    }
    boolean waiting(Player p){return waiting.contains(p.getUniqueId());}
    @EventHandler public void join(PlayerJoinEvent e){enter(e.getPlayer());}
    @EventHandler public void quit(PlayerQuitEvent e){waiting.remove(e.getPlayer().getUniqueId());}
    void enter(Player p){
        try{
            var book=office.book;String account=p.getUniqueId().toString();int f=book.family(account);
            if(book.named(f) || (f==0 && book.s.number("SELECT count(*) FROM clan_name c JOIN family f ON f.id=c.family WHERE account=?",account)>0))return;
            if(f!=0 && book.rep(f)==0)return; // The existing succession dialog first resolves the new representative.
            waiting.add(p.getUniqueId());
            Bukkit.getScheduler().runTaskLater(office.realm.plugin,()->{if(p.isOnline() && waiting(p))form(p,"","","");},10);
        }catch(SQLException ex){throw new IllegalStateException(ex);}
    }
    void form(Player p,String surname,String given,String error){
        var body=new ArrayList<io.papermc.paper.registry.data.dialog.body.DialogBody>();
        body.add(text("先选宗族姓氏，再选你本人的名字。两栏分别全服查重，登记后可开始经营。"));
        if(!error.isEmpty())body.add(text(error));
        var fields=List.<DialogInput>of(DialogInput.text("clan",220,Component.text("宗族姓氏"),true,surname,24,null),
                DialogInput.text("given",220,Component.text("名字"),true,given,24,null));
        var submit=DialogAction.customClick((reply,viewer)->{
            if(!p.equals(viewer))return;
            String clan=Objects.toString(reply.getText("clan"),""),first=Objects.toString(reply.getText("given"),"");
            Bukkit.getScheduler().runTask(office.realm.plugin,()->{
                if(!p.isOnline() || !waiting(p))return;
                try{
                    int f=office.book.family(p.getUniqueId().toString());
                    String emblem=f==0?"麦穗":office.book.s.value("SELECT emblem FROM family WHERE id=?",f);
                    f=office.book.chooseName(p.getUniqueId().toString(),clan,first,emblem);
                    office.attach(p,office.book.rep(f));waiting.remove(p.getUniqueId());p.closeDialog();
                    p.sendMessage("家籍已登记。双手留空，潜行按交换副手键可打开经营簿。");
                    if(p.getWorld()==office.realm.world)p.performCommand("realm");
                }catch(IllegalArgumentException ex){form(p,clan,first,ex.getMessage());}
                catch(SQLException ex){office.realm.plugin.getLogger().warning(ex.toString());form(p,clan,first,"登记暂未写入，请重试");}
            });
        },ClickCallback.Options.builder().uses(ClickCallback.UNLIMITED_USES).lifetime(java.time.Duration.ofDays(2)).build());
        var base=DialogBase.builder(Component.text("立籍 · 宗族与本人")).body(body).inputs(fields).canCloseWithEscape(false).pause(false).build();
        var button=ActionButton.create(Component.text("登记并入世"),null,140,submit);
        p.showDialog(Dialog.create(b->b.empty().base(base).type(DialogType.multiAction(List.of(button),null,1))));
    }
    @EventHandler(priority=EventPriority.LOWEST) public void move(PlayerMoveEvent e){if(waiting(e.getPlayer()) && e.hasChangedPosition())e.setCancelled(true);}
    @EventHandler(priority=EventPriority.LOWEST) public void command(PlayerCommandPreprocessEvent e){if(waiting(e.getPlayer())){e.setCancelled(true);form(e.getPlayer(),"","","请先登记家籍");}}
    @EventHandler(priority=EventPriority.LOWEST) public void interact(PlayerInteractEvent e){if(waiting(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.LOWEST) public void entity(PlayerInteractEntityEvent e){if(waiting(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.LOWEST) public void inventory(InventoryOpenEvent e){if(e.getPlayer() instanceof Player p && waiting(p))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.LOWEST) public void damage(EntityDamageEvent e){
        if(e.getEntity() instanceof Player p && waiting(p) || e.getDamageSource().getCausingEntity() instanceof Player attacker && waiting(attacker))e.setCancelled(true);
    }
}
