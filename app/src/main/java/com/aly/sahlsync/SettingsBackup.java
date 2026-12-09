package com.aly.sahlsync;

import org.json.*;

/** Portable settings only. Credentials, local grants and sync baselines are never copied. */
final class SettingsBackup {
 static final String FILE_NAME="sahl-sync-config.json";
 private static final String[] CLOUD={"name","provider","remote","remoteName","direction","syncDeletions","exclude","keepVersions","daily","scheduleMode","scheduleDate","scheduleInterval","scheduleDays","scheduleHour","scheduleMinute","notify","unmetered","charging"};
 private static final String[] LAN={"name","mode","deletions","autoMinutes","autoTime","autoCharging"};
 private static JSONObject copy(JSONObject source,String[] fields)throws JSONException{
  JSONObject result=new JSONObject();
  for(String field:fields)if(source.has(field))result.put(field,source.get(field));
  return result;
 }
 static JSONObject exportConfig(JSONArray cloud,JSONArray lan)throws JSONException{
  JSONArray clouds=new JSONArray(),lans=new JSONArray();
  for(int i=0;i<cloud.length();i++)clouds.put(copy(cloud.getJSONObject(i),CLOUD));
  for(int i=0;i<lan.length();i++)lans.put(copy(lan.getJSONObject(i),LAN));
  return new JSONObject().put("appId","com.aly.sahlsync").put("schemaVersion",1).put("cloudPairs",clouds).put("lanPairs",lans);
 }
 static JSONObject parse(String raw)throws JSONException{
  JSONObject root=new JSONObject(raw);
  if(!"com.aly.sahlsync".equals(root.get("appId"))||!(root.get("schemaVersion") instanceof Integer)||root.getInt("schemaVersion")!=1)throw new JSONException("Unsupported configuration");
  JSONArray cloud=root.getJSONArray("cloudPairs"),lan=root.getJSONArray("lanPairs");
  if(cloud.length()+lan.length()>500)throw new JSONException("Too many pairs");
  for(int i=0;i<cloud.length();i++){
   JSONObject p=cloud.getJSONObject(i);required(p,"name");required(p,"provider");required(p,"remote");required(p,"direction");
   if(!java.util.Arrays.asList("upload","download","newest").contains(p.getString("direction")))throw new JSONException("Invalid direction");
   if(!java.util.Arrays.asList("onedrive","gdrive").contains(p.getString("provider")))throw new JSONException("Invalid provider");
   validate(p,CLOUD);
  }
  for(int i=0;i<lan.length();i++){JSONObject p=lan.getJSONObject(i);required(p,"name");if(!(p.get("mode") instanceof String))throw new JSONException("Invalid mode");validate(p,LAN);}
  return exportConfig(cloud,lan);
 }
 private static void required(JSONObject p,String key)throws JSONException{
  if(!(p.get(key) instanceof String)||p.getString(key).trim().isEmpty())throw new JSONException("Missing field: "+key);
 }
 private static void validate(JSONObject p,String[] fields)throws JSONException{
  for(String key:fields)if(p.has(key)){
   Object v=p.get(key);
   if(java.util.Arrays.asList("name","provider","remote","remoteName","direction","exclude","mode").contains(key)){if(!(v instanceof String))throw new JSONException("Invalid text");}
   else if(java.util.Arrays.asList("syncDeletions","daily","notify","unmetered","charging","deletions","autoCharging").contains(key)){if(!(v instanceof Boolean))throw new JSONException("Invalid flag");}
   else if(!(v instanceof Number)||((Number)v).doubleValue()!=((Number)v).longValue())throw new JSONException("Invalid number");
  }
 }
 private SettingsBackup(){}
}
