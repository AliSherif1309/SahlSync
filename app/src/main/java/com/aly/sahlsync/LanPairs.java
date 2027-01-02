package com.aly.sahlsync;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class LanPairs {
 private final SharedPreferences settings;
 interface Codec { byte[] encrypt(byte[] plain)throws Exception; byte[] decrypt(byte[] raw)throws Exception; }
 private final Codec codec;
 LanPairs(SharedPreferences settings,Codec codec){this.settings=settings;this.codec=codec;}
 LanPairs(SharedPreferences settings){this(settings,null);}
 static Codec credentialCodec(javax.crypto.SecretKey key){return new Codec(){
  public byte[] encrypt(byte[] plain)throws Exception{
   javax.crypto.Cipher cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
   cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,key);
   byte[] data=cipher.doFinal(plain),raw=new byte[12+data.length];
   System.arraycopy(cipher.getIV(),0,raw,0,12);System.arraycopy(data,0,raw,12,data.length);return raw;
  }
  public byte[] decrypt(byte[] raw)throws Exception{
   if(raw.length<28)throw new java.io.IOException("Invalid encrypted LAN credentials");
   javax.crypto.Cipher cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
   cipher.init(javax.crypto.Cipher.DECRYPT_MODE,key,new javax.crypto.spec.GCMParameterSpec(128,raw,0,12));
   return cipher.doFinal(raw,12,raw.length-12);
  }
 };}
 private Codec codec()throws Exception{return codec!=null?codec:credentialCodec(GoogleAuth.storageKey("sahl_sync_lan_credentials"));}
 static LanPairs open(Context context){return new LanPairs(context.getSharedPreferences("lan-sync",Context.MODE_PRIVATE));}

 static final class Pair {
  final String id;
  String name,code="",tree="",mode="",result="",archiveKey="";
  boolean legacyArchive;
  long lastCompleted;
  int autoMinutes,autoTime=-1;
  boolean deletions=true,autoCharging;
  Pair(String id,String name){this.id=id;this.name=name;}
  boolean ready(){return !code.isEmpty()&&!tree.isEmpty();}

  void remap(String newTree,java.util.function.Consumer<String> clearBaseline){
   String[] fields=code.trim().split("\\s+");
   String identity=fields.length==4?fields[2]:"";
   String previous=LanRunner.archiveKey(this,identity);
   if(!previous.isEmpty())clearBaseline.accept(previous);
   tree=newTree;
   archiveKey=UUID.randomUUID().toString();
   legacyArchive=false;
   result="";
   lastCompleted=0;
  }
 }

 List<Pair> list()throws JSONException{
  synchronized(LanPairs.class){
   List<Pair> pairs=new ArrayList<>();
   String stored;
   String secure=settings.getString("folderPairsEncrypted",null);
   boolean migrate=secure==null||settings.contains("folderPairs")||settings.contains("code");
   try{
    stored=secure!=null?new String(codec().decrypt(java.util.Base64.getDecoder().decode(secure)),java.nio.charset.StandardCharsets.UTF_8):settings.getString("folderPairs",null);
   }catch(Exception error){throw new JSONException("Could not decrypt LAN credentials; stored data has been kept.");}
   if(stored==null){
    Pair first=new Pair(UUID.randomUUID().toString(),"Folder pair 1");
    first.code=settings.getString("code","");
    first.tree=settings.getString("tree","");
    first.mode=settings.getString("mode","");
    first.result=settings.getString("result","");
    first.legacyArchive=!first.code.isEmpty();
    pairs.add(first);
    save(pairs);
    return pairs;
   }
   JSONArray items=new JSONArray(stored);
   for(int i=0;i<items.length();i++){
    JSONObject value=items.getJSONObject(i);
    Pair pair=new Pair(value.getString("id"),value.getString("name"));
    pair.code=value.optString("code");pair.tree=value.optString("tree");pair.mode=value.optString("mode");
    pair.result=value.optString("result");pair.archiveKey=value.optString("archiveKey");
    pair.legacyArchive=value.optBoolean("legacyArchive");pair.lastCompleted=value.optLong("lastCompleted");
    pair.autoMinutes=value.optInt("autoMinutes");pair.autoTime=value.optInt("autoTime",-1);pair.deletions=value.optBoolean("deletions",true);pair.autoCharging=value.optBoolean("autoCharging");
    pairs.add(pair);
   }
   if(migrate)save(pairs);
   return pairs;
  }
 }

 Pair add(String name)throws JSONException{
  synchronized(LanPairs.class){
   Pair pair=new Pair(UUID.randomUUID().toString(),name);
   List<Pair> pairs=list();
   pairs.add(pair);
   save(pairs);
   return pair;
  }
 }

 void update(Pair pair)throws JSONException{
  synchronized(LanPairs.class){
   List<Pair> pairs=list();
   for(int i=0;i<pairs.size();i++){
    if(pairs.get(i).id.equals(pair.id)){pairs.set(i,pair);save(pairs);return;}
   }
  }
 }

 boolean updateCode(Pair run,String originalCode,String newCode)throws JSONException{
  synchronized(LanPairs.class){
   Pair current=get(run.id);
   if(current==null||!current.tree.equals(run.tree)||!current.archiveKey.equals(run.archiveKey)
    ||!current.code.equals(originalCode))return false;
   current.code=newCode;
   update(current);
   return true;
  }
 }

 void recordResult(Pair run,String originalCode)throws JSONException{
  synchronized(LanPairs.class){
   Pair current=get(run.id);
   if(current==null||!current.tree.equals(run.tree)||!current.archiveKey.equals(run.archiveKey)
    ||!current.code.equals(originalCode))return;
   current.code=run.code;
   current.result=run.result;
   current.lastCompleted=run.lastCompleted;
   update(current);
  }
 }

 Pair get(String id)throws JSONException{
  for(Pair pair:list())if(pair.id.equals(id))return pair;
  return null;
 }

 String activeId(){return settings.getString("activeFolderPair","");}
 void remove(String id)throws JSONException{
  synchronized(LanPairs.class){
   List<Pair> pairs=list();
   pairs.removeIf(p->p.id.equals(id));
   save(pairs);
   if(id.equals(activeId()))settings.edit().remove("activeFolderPair").apply();
  }
 }

 void select(String id){settings.edit().putString("activeFolderPair",id).apply();}

 private void save(List<Pair> pairs)throws JSONException{
  JSONArray items=new JSONArray();
  for(Pair p:pairs)items.put(new JSONObject().put("id",p.id).put("name",p.name)
   .put("code",p.code).put("tree",p.tree).put("mode",p.mode).put("result",p.result)
   .put("archiveKey",p.archiveKey).put("legacyArchive",p.legacyArchive).put("lastCompleted",p.lastCompleted)
   .put("autoMinutes",p.autoMinutes).put("autoTime",p.autoTime).put("deletions",p.deletions).put("autoCharging",p.autoCharging));
  try{
   byte[] raw=codec().encrypt(items.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
   // SharedPreferences commits its XML via AtomicFile. Ciphertext publication and
   // removal of both legacy plaintext formats therefore form one atomic update.
   if(!settings.edit().putString("folderPairsEncrypted",java.util.Base64.getEncoder().encodeToString(raw))
    .remove("folderPairs").remove("code").commit())throw new java.io.IOException("Could not commit LAN credentials");
  }catch(Exception error){throw new JSONException("Could not securely save LAN credentials; stored data has been kept.");}
 }
}
