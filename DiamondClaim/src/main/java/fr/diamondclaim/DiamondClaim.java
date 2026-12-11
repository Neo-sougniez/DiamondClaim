package fr.diamondclaim;

import java.util.*;
import net.minecraft.commands.Commands;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

@Mod("diamondclaim")
public class DiamondClaim {
    public DiamondClaim() { MinecraftForge.EVENT_BUS.register(this); }
    record Claim(UUID owner, String name, Set<UUID> trusted) {}
    static class Data extends SavedData {
        final Map<String, Claim> claims = new HashMap<>();
        static Data load(CompoundTag tag) {
            Data d = new Data();
            ListTag list = tag.getList("claims", Tag.TAG_COMPOUND);
            for (int i=0;i<list.size();i++) {
                CompoundTag c = list.getCompound(i);
                Set<UUID> trusted = new HashSet<>();
                ListTag t = c.getList("trusted", Tag.TAG_STRING);
                for(int j=0;j<t.size();j++) trusted.add(UUID.fromString(t.getString(j)));
                d.claims.put(c.getString("key"),new Claim(c.getUUID("owner"),c.getString("name"),trusted));
            }
            return d;
        }
        @Override public CompoundTag save(CompoundTag tag) {
            ListTag list = new ListTag();
            claims.forEach((key,c)-> {
                CompoundTag n = new CompoundTag(); n.putString("key",key); n.putUUID("owner",c.owner()); n.putString("name",c.name());
                ListTag t = new ListTag(); c.trusted().forEach(u->t.add(StringTag.valueOf(u.toString()))); n.put("trusted",t); list.add(n);
            });
            tag.put("claims",list); return tag;
        }
    }
    static Data data(ServerLevel l) { return l.getServer().overworld().getDataStorage().computeIfAbsent(Data::load,Data::new,"diamondclaim"); }
    static String key(ServerLevel l, BlockPos p) { ChunkPos c = new ChunkPos(p); return l.dimension().location()+" / "+c.x+" / "+c.z; }
    static Claim claim(ServerPlayer p) { return data(p.serverLevel()).claims.get(key(p.serverLevel(),p.blockPosition())); }
    static int msg(ServerPlayer p,String s,int result) { p.sendSystemMessage(Component.literal(s)); return result; }
    static boolean allowed(ServerPlayer p, BlockPos pos) {
        Claim c = data(p.serverLevel()).claims.get(key(p.serverLevel(),pos));
        return c==null || c.owner().equals(p.getUUID()) || c.trusted().contains(p.getUUID());
    }
    static int buy(ServerPlayer p) {
        if(claim(p)!=null) return msg(p,"Chunk deja reserve.",0);
        var inv=p.getInventory(); int count=0;
        for(var s:inv.items) if(s.is(Items.DIAMOND)) count+=s.getCount();
        if(count<10) return msg(p,"Il faut 10 diamants.",0);
        int left=10;
        for(var s:inv.items) if(s.is(Items.DIAMOND)&&left>0) { int n=Math.min(left,s.getCount()); s.shrink(n); left-=n; }
        inv.setChanged(); Data d=data(p.serverLevel());
        d.claims.put(key(p.serverLevel(),p.blockPosition()),new Claim(p.getUUID(),p.getGameProfile().getName(),new HashSet<>())); d.setDirty();
        return msg(p,"Chunk achete pour 10 diamants !",1);
    }
    static int remove(ServerPlayer p) {
        Claim c=claim(p); if(c==null||!c.owner().equals(p.getUUID())) return msg(p,"Ce chunk ne vous appartient pas.",0);
        Data d=data(p.serverLevel()); d.claims.remove(key(p.serverLevel(),p.blockPosition())); d.setDirty(); return msg(p,"Chunk libere, sans remboursement.",1);
    }
    static int trust(ServerPlayer p,ServerPlayer other,boolean add) {
        Claim c=claim(p); if(c==null||!c.owner().equals(p.getUUID())) return msg(p,"Ce chunk ne vous appartient pas.",0);
        if(add)c.trusted().add(other.getUUID()); else c.trusted().remove(other.getUUID()); data(p.serverLevel()).setDirty(); return msg(p,"Autorisation mise a jour.",1);
    }
    @SubscribeEvent public void commands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("claim").executes(c->buy(c.getSource().getPlayerOrException()))
            .then(Commands.literal("info").executes(c->{var p=c.getSource().getPlayerOrException(); var a=claim(p); return msg(p,a==null?"Chunk libre.":"Proprietaire : "+a.name(),1);}))
            .then(Commands.literal("list").executes(c->{var p=c.getSource().getPlayerOrException(); int n=0; for(var a:data(p.serverLevel()).claims.entrySet()) if(a.getValue().owner().equals(p.getUUID())) {msg(p,a.getKey(),1);n++;} return msg(p,"Total : "+n,1);}))
            .then(Commands.literal("trust").then(Commands.argument("joueur",EntityArgument.player()).executes(c->trust(c.getSource().getPlayerOrException(),EntityArgument.getPlayer(c,"joueur"),true))))
            .then(Commands.literal("untrust").then(Commands.argument("joueur",EntityArgument.player()).executes(c->trust(c.getSource().getPlayerOrException(),EntityArgument.getPlayer(c,"joueur"),false)))));
        e.getDispatcher().register(Commands.literal("unclaim").executes(c->remove(c.getSource().getPlayerOrException())));
    }
    @SubscribeEvent public void breaking(BlockEvent.BreakEvent e) { if(e.getPlayer() instanceof ServerPlayer p && !allowed(p,e.getPos())) {e.setCanceled(true);msg(p,"Chunk protege.",0);} }
    @SubscribeEvent public void placing(BlockEvent.EntityPlaceEvent e) { if(e.getEntity() instanceof ServerPlayer p && !allowed(p,e.getPos())) {e.setCanceled(true);msg(p,"Chunk protege.",0);} }
    @SubscribeEvent public void multi(BlockEvent.EntityMultiPlaceEvent e) { if(e.getEntity() instanceof ServerPlayer p && e.getReplacedBlockSnapshots().stream().anyMatch(s->!allowed(p,s.getPos()))) e.setCanceled(true); }
    @SubscribeEvent public void interact(PlayerInteractEvent.RightClickBlock e) { if(e.getEntity() instanceof ServerPlayer p && !allowed(p,e.getPos())) {e.setCanceled(true);msg(p,"Chunk protege.",0);} }
    @SubscribeEvent public void explosion(ExplosionEvent.Detonate e) { if(e.getLevel() instanceof ServerLevel l) e.getAffectedBlocks().removeIf(p->data(l).claims.containsKey(key(l,p))); }
}
