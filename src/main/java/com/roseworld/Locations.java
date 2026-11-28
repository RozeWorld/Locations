package com.roseworld;
import com.roseworld.api.RoseAPI;
import com.roseworld.api.database.*;
import com.roseworld.api.player.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.*;
import java.util.concurrent.*;
import java.sql.*;
public final class Locations extends JavaPlugin {
    private DatabaseService db;
    private PlayerService players;
    private CompletableFuture<Void> ready;
    @Override public void onEnable() {
        var rose=RoseAPI.require(this);
        db=rose.database().orElseThrow();
        players=rose.findService(PlayerService.class).orElseThrow();
        ready=rose.findService(MigrationService.class).orElseThrow().migrate("locations",List.of(new Migration(1,"CREATE TABLE IF NOT EXISTS rk_location(rowid INT NOT NULL AUTO_INCREMENT PRIMARY KEY,id INT,name VARCHAR(32),x INT,y INT,z INT,dim VARCHAR(100),public BOOLEAN,INDEX(id,public,name,x,y,z))")));
    }
    private record Point(int x,int y,int z,String world) {
        static Point of(Location l){return new Point(l.getBlockX(),l.getBlockY(),l.getBlockZ(),l.getWorld().getName());}
        public String toString(){return x+" "+y+" "+z+" in "+world;}
    }
    private void reply(UUID uuid,String message) {
        if(!isEnabled())return;
        getServer().getScheduler().runTask(this,()->{var p=getServer().getPlayer(uuid);if(p!=null)p.sendMessage(message);});
    }
    private static String name(String[] args,int from,int to){
        String n=String.join(" ",Arrays.copyOfRange(args,from,to));
        if(n.isBlank()||n.length()>32)throw new IllegalArgumentException("Location name must contain 1–32 characters");
        return n;
    }
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args){
        if(!(sender instanceof Player p)){sender.sendMessage("Players only.");return true;}
        UUID uuid=p.getUniqueId(); Point current=Point.of(p.getLocation());
        if(command.getName().equals("xyz")){
            if(args.length==0){p.sendMessage("/xyz <player> [location <name>]");return true;}
            var target=getServer().getPlayerExact(args[0]);
            if(target==null){p.sendMessage("Player not online.");return true;}
            UUID recipient=target.getUniqueId();String author=p.getName();
            if(args.length==1){target.sendMessage(author+"'s coordinates: "+current);return true;}
            if(args.length<3||!args[1].equalsIgnoreCase("location"))return false;
            String saved=String.join(" ",Arrays.copyOfRange(args,2,args.length));
            run(uuid,(id,conn)->{String value=read(conn,id,saved);if(value==null)return "Location not found.";reply(recipient,author+" shared "+saved+": "+value);return "Location shared.";});return true;
        }
        if(args.length==0){p.sendMessage("/locations list | create <name> | get <name> | delete <name> | edit <name> <name|coordinates|world> <value>");return true;}
        try {
            String action=args[0].toLowerCase(Locale.ROOT);
            if(action.equals("list")){run(uuid,(id,conn)->{try(var s=conn.prepareStatement("SELECT name FROM rk_location WHERE id=? ORDER BY name")){s.setInt(1,id);try(var rs=s.executeQuery()){var names=new ArrayList<String>();while(rs.next())names.add(rs.getString(1));return names.isEmpty()?"No saved locations.":String.join(", ",names);}}});return true;}
            if(args.length<2)throw new IllegalArgumentException("Specify a location name.");
            if(action.equals("create")){
                Point point=current;int start=1;
                if(args.length>=5){try{int x=Integer.parseInt(args[1]),y=Integer.parseInt(args[2]),z=Integer.parseInt(args[3]);point=new Point(x,y,z,current.world());start=4;if(args.length>=6&&getServer().getWorld(args[4])!=null){point=new Point(x,y,z,args[4]);start=5;}}catch(NumberFormatException ignored){}}
                String n=name(args,start,args.length);Point pos=point;
                run(uuid,(id,conn)->{if(read(conn,id,n)!=null)return "Location already exists.";try(var s=conn.prepareStatement("INSERT INTO rk_location(id,name,x,y,z,dim,public) VALUES (?,?,?,?,?,?,FALSE)")){s.setInt(1,id);s.setString(2,n);s.setInt(3,pos.x());s.setInt(4,pos.y());s.setInt(5,pos.z());s.setString(6,pos.world());s.executeUpdate();return "Created "+n;}});return true;
            }
            if(action.equals("get")||action.equals("delete")){
                String n=name(args,1,args.length);
                run(uuid,(id,conn)->{if(action.equals("get")){String v=read(conn,id,n);return v==null?"Location not found.":n+": "+v;}try(var s=conn.prepareStatement("DELETE FROM rk_location WHERE id=? AND name=?")){s.setInt(1,id);s.setString(2,n);return s.executeUpdate()==0?"Location not found.":"Deleted "+n;}});return true;
            }
            if(action.equals("edit")&&args.length>=4){
                String n=args[1],field=args[2];String sql;Object[] values;
                switch(field){
                    case "name" -> {sql="name=?";values=new Object[]{name(args,3,args.length)};}
                    case "coordinates" -> {if(args.length!=6)throw new IllegalArgumentException("Specify x y z.");sql="x=?,y=?,z=?";values=new Object[]{Integer.parseInt(args[3]),Integer.parseInt(args[4]),Integer.parseInt(args[5])};}
                    case "world" -> {if(getServer().getWorld(args[3])==null)throw new IllegalArgumentException("Unknown world.");sql="dim=?";values=new Object[]{args[3]};}
                    default -> throw new IllegalArgumentException("Unknown field.");
                }
                run(uuid,(id,conn)->{try(var s=conn.prepareStatement("UPDATE rk_location SET "+sql+" WHERE id=? AND name=?")){int i=1;for(Object v:values)s.setObject(i++,v);s.setInt(i++,id);s.setString(i,n);return s.executeUpdate()==0?"Location not found or unchanged.":"Updated "+n;}});return true;
            }
            p.sendMessage("Unknown command.");
        }catch(IllegalArgumentException e){p.sendMessage(e.getMessage());}
        return true;
    }
    private static String read(Connection conn,int id,String name)throws SQLException{
        try(var s=conn.prepareStatement("SELECT x,y,z,dim FROM rk_location WHERE id=? AND name=?")){s.setInt(1,id);s.setString(2,name);try(var rs=s.executeQuery()){return rs.next()?new Point(rs.getInt(1),rs.getInt(2),rs.getInt(3),rs.getString(4)).toString():null;}}
    }
    @FunctionalInterface private interface Work {String run(int id,Connection conn)throws SQLException;}
    private void run(UUID uuid,Work work){
        ready.thenCompose(v->players.find(uuid)).thenCompose(identity->db.execute(conn->work.run(identity.orElseThrow().id(),conn))).whenComplete((message,error)->{
            if(error!=null){getLogger().log(java.util.logging.Level.WARNING,"Location operation failed",error);reply(uuid,"Location operation failed.");}else reply(uuid,message);
        });
    }
}
