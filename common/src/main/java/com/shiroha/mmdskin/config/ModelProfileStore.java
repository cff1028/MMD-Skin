package com.shiroha.mmdskin.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;

/** Model-directory profiles and a separate, copied global default. All writes publish atomically. */
public final class ModelProfileStore {
    public static final String MODEL_FILE="mmdskin-profiles.json", DEFAULT_FILE="model_defaults.json";
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    public static final class Profile {
        public int schemaVersion=1;
        public VrCalibrationData calibration;
        public HeldItemProfiles heldItems;
        Profile copy(){Profile p=new Profile();p.calibration=calibration;p.heldItems=heldItems==null?null:heldItems.copy();return p;}
    }
    private final Supplier<Path> modelRoot,configRoot;
    private final Map<String,Profile> cache=new HashMap<>();
    private final Map<String,HeldItemProfiles> previews=new HashMap<>();
    private Profile defaults;
    private final Map<Path,IllegalStateException> readFailures=new HashMap<>();
    public ModelProfileStore(Supplier<Path> modelRoot,Supplier<Path> configRoot){this.modelRoot=modelRoot;this.configRoot=configRoot;}
    public Path modelFile(String name){
        if(name==null||name.isBlank()||name.equals(".")||name.equals("..")||name.contains("/")||name.contains("\\")||name.contains(":"))throw new IllegalArgumentException("无效模型目录名");
        Path root=modelRoot.get().toAbsolutePath().normalize(),folder=root.resolve(name).normalize();
        if(!folder.getParent().equals(root))throw new IllegalArgumentException("无效模型目录");
        return folder.resolve(MODEL_FILE);
    }
    public Path defaultFile(){return configRoot.get().resolve(DEFAULT_FILE);}
    public synchronized boolean available(String name){return Files.isDirectory(modelFile(name).getParent());}
    private Profile defaults(){if(defaults==null)defaults=read(defaultFile());return defaults;}
    private Profile profile(String name){return cache.computeIfAbsent(name,n->read(modelFile(n)));}
    public synchronized void migrate(String name,ModelConfigData legacy,boolean legacyExists){
        Path file=modelFile(name);if(Files.exists(file)||cache.containsKey(name)||!legacyExists||!available(name))return;
        Profile next=new Profile();
        VrCalibrationData calibration=VrCalibrationData.from(legacy);
        if(!calibration.equals(VrCalibrationData.defaults()))next.calibration=calibration;
        HeldItemTransform item=HeldItemTransform.from(legacy);
        if(!item.equals(HeldItemTransform.defaults())){next.heldItems=new HeldItemProfiles();next.heldItems.defaultTransform=item;}
        // A null section is an explicit inheritance marker, preventing deleted values
        // from being resurrected out of the legacy file on the next startup.
        write(file,next);cache.put(name,next);
    }
    public synchronized VrCalibrationData calibration(String name){var local=profile(name).calibration;return local!=null?local:defaults().calibration!=null?defaults().calibration:VrCalibrationData.defaults();}
    public synchronized boolean hasCalibration(String name){return profile(name).calibration!=null;}
    public synchronized boolean hasItems(String name){return profile(name).heldItems!=null;}
    public synchronized void saveCalibration(String name,VrCalibrationData value){Profile next=profile(name).copy();next.calibration=value;save(name,next);}
    public synchronized void defaultCalibration(VrCalibrationData value){Profile next=defaults().copy();next.calibration=value;write(defaultFile(),next);defaults=next;}
    public synchronized boolean hasDefaultCalibration(){return defaults().calibration!=null;}
    public synchronized boolean hasDefaultItems(){return defaults().heldItems!=null;}
    public synchronized VrCalibrationData globalCalibration(){return defaults().calibration==null?VrCalibrationData.defaults():defaults().calibration;}
    public synchronized HeldItemProfiles savedItems(String name){var local=profile(name).heldItems;return local!=null?local.copy():globalItems();}
    public synchronized HeldItemProfiles items(String name){return liveItems(name).copy();}
    public synchronized HeldItemProfiles globalItems(){return defaults().heldItems==null?new HeldItemProfiles():defaults().heldItems.copy();}
    private HeldItemProfiles liveItems(String name){
        var preview=previews.get(name);if(preview!=null)return preview;
        var local=profile(name).heldItems;return local!=null?local:defaults().heldItems!=null?defaults().heldItems:EMPTY;
    }
    private static final HeldItemProfiles EMPTY=new HeldItemProfiles();
    public synchronized HeldItemProfiles.Resolution resolve(String name,String item,Collection<String> tags){return liveItems(name).resolve(item,tags);}
    public synchronized void previewItems(String name,HeldItemProfiles items){if(items==null)previews.remove(name);else previews.put(name,items.copy());}
    public synchronized void saveItems(String name,HeldItemProfiles items){Profile next=profile(name).copy();next.heldItems=items==null?null:items.copy();save(name,next);previews.remove(name);}
    public synchronized void defaultItems(HeldItemProfiles items){Profile next=defaults().copy();next.heldItems=items==null?null:items.copy();write(defaultFile(),next);defaults=next;}
    private void save(String name,Profile next){if(!available(name))throw new IllegalStateException("模型目录不存在，无法保存配置");write(modelFile(name),next);cache.put(name,next);}
    public synchronized void invalidate(){cache.clear();previews.clear();readFailures.clear();defaults=null;}
    private Profile read(Path file){
        if(readFailures.containsKey(file))throw readFailures.get(file);
        if(!Files.exists(file))return new Profile();
        try(var reader=Files.newBufferedReader(file,StandardCharsets.UTF_8)){
            Profile p=JSON.fromJson(reader,Profile.class);
            if(p==null||p.schemaVersion!=1)throw new IOException("不支持的配置版本");return p.copy();
        }catch(Exception failure){var error=new IllegalStateException("无法读取配置 "+file.getFileName()+"；原文件已保留",failure);readFailures.put(file,error);throw error;}
    }
    private static void write(Path file,Profile value){
        Path temporary=null;
        try{
            Files.createDirectories(file.getParent());temporary=Files.createTempFile(file.getParent(),".mmdskin-profile-",".tmp");
            Files.writeString(temporary,JSON.toJson(value),StandardCharsets.UTF_8);
            try{Files.move(temporary,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(AtomicMoveNotSupportedException unsupported){Files.move(temporary,file,StandardCopyOption.REPLACE_EXISTING);}
        }catch(IOException failure){throw new IllegalStateException("配置保存失败："+file,failure);}
        finally{if(temporary!=null)try{Files.deleteIfExists(temporary);}catch(IOException ignored){}}
    }
}
