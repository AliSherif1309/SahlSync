package com.aly.sahlsync;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.json.*;
import static org.junit.Assert.*;
@org.robolectric.annotation.Config(sdk=28)
@RunWith(RobolectricTestRunner.class)
public class SettingsBackupTest {
 @Test public void roundTripAndNoSecrets()throws Exception{
  JSONObject cloud=new JSONObject().put("name","Work").put("provider","onedrive").put("remote","folder").put("direction","upload").put("refreshToken","SECRET_REFRESH").put("accessToken","SECRET_OAUTH").put("msalCache","SECRET_CACHE");
  JSONObject lan=new JSONObject().put("name","PC").put("mode","upload").put("code","SECRET_BEARER").put("password","SECRET_PASSWORD");
  String exported=SettingsBackup.exportConfig(new JSONArray().put(cloud),new JSONArray().put(lan)).toString();
  assertFalse(exported.contains("SECRET"));assertFalse(exported.contains("Token"));assertFalse(exported.contains("password"));assertFalse(exported.contains("code"));
  JSONObject restored=SettingsBackup.parse(exported);
  assertEquals("Work",restored.getJSONArray("cloudPairs").getJSONObject(0).getString("name"));
  assertEquals("PC",restored.getJSONArray("lanPairs").getJSONObject(0).getString("name"));
 }
 @Test public void rejectsInvalidDocuments()throws Exception{
  JSONObject base=SettingsBackup.exportConfig(new JSONArray(),new JSONArray());
  for(String raw:new String[]{"broken",base.toString().replace("com.aly.sahlsync","other"),base.toString().replace("\"schemaVersion\":1","\"schemaVersion\":2"),"{}"}){
   try{SettingsBackup.parse(raw);fail("Accepted invalid configuration");}catch(JSONException expected){}
  }
 }
}
