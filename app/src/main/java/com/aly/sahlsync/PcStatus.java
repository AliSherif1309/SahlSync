package com.aly.sahlsync;

import java.time.Instant;
import java.util.*;
import org.json.*;

/** Model and strict JSON parser for _sahl_pc_status.json & _sahl_pc_command.json. */
final class PcStatus {
 static final String STATUS_FILE = "_sahl_pc_status.json";
 static final String COMMAND_FILE = "_sahl_pc_command.json";

 static final class ProfileStatus {
  final String id;
  final String name;
  final String stage;
  final String mode;
  final String status;
  final double percent;
  final double uploadedGb;
  final double totalGb;
  final int filesDone;
  final int filesTotal;
  final String speedText;
  final String etaText;
  final int batchNum;
  final String currentAction;
  final String lastError;
  final boolean onlineOnlyDehydrate;

  ProfileStatus(
   String id, String name, String stage, String mode, String status,
   double percent, double uploadedGb, double totalGb, int filesDone, int filesTotal,
   String speedText, String etaText, int batchNum, String currentAction,
   String lastError, boolean onlineOnlyDehydrate
  ) {
   this.id = id;
   this.name = name;
   this.stage = stage;
   this.mode = mode;
   this.status = status;
   this.percent = Math.max(0.0, Math.min(100.0, percent));
   this.uploadedGb = Math.max(0.0, uploadedGb);
   this.totalGb = Math.max(0.0, totalGb);
   this.filesDone = Math.max(0, filesDone);
   this.filesTotal = Math.max(0, filesTotal);
   this.speedText = speedText;
   this.etaText = etaText;
   this.batchNum = Math.max(0, batchNum);
   this.currentAction = currentAction;
   this.lastError = lastError;
   this.onlineOnlyDehydrate = onlineOnlyDehydrate;
  }

  static ProfileStatus fromJson(JSONObject obj) {
   return new ProfileStatus(
    obj.optString("id", ""),
    obj.optString("name", "Cloud Profile"),
    obj.optString("stage", "SEEDING"),
    obj.optString("mode", "two_way"),
    obj.optString("status", "idle"),
    obj.optDouble("percent", 0.0),
    obj.optDouble("uploaded_gb", 0.0),
    obj.optDouble("total_gb", 0.0),
    obj.optInt("files_done", 0),
    obj.optInt("files_total", 0),
    obj.optString("speed_text", ""),
    obj.optString("eta_text", ""),
    obj.optInt("batch_num", 0),
    obj.optString("current_action", ""),
    obj.optString("last_error", ""),
    obj.optBoolean("online_only_dehydrate", false)
   );
  }
 }

 final int schemaVersion;
 final String pcName;
 final String appVersion;
 final String updatedAt;
 final double diskFreeGb;
 final String overallState;
 final boolean paused;
 final List<ProfileStatus> profiles;

 PcStatus(
  int schemaVersion, String pcName, String appVersion, String updatedAt,
  double diskFreeGb, String overallState, boolean paused, List<ProfileStatus> profiles
 ) {
  this.schemaVersion = schemaVersion;
  this.pcName = pcName;
  this.appVersion = appVersion;
  this.updatedAt = updatedAt;
  this.diskFreeGb = diskFreeGb;
  this.overallState = overallState;
  this.paused = paused;
  this.profiles = Collections.unmodifiableList(new ArrayList<>(profiles));
 }

 int overallPercent() {
  if (profiles.isEmpty()) return 0;
  double sum = 0.0;
  for (ProfileStatus p : profiles) sum += p.percent;
  return (int) Math.round(Math.max(0.0, Math.min(100.0, sum / profiles.size())));
 }

 long updatedAgeMinutes(long nowMillis) {
  if (updatedAt == null || updatedAt.isEmpty()) return -1;
  try {
   long updatedMillis = Instant.parse(updatedAt).toEpochMilli();
   long diff = Math.max(0L, nowMillis - updatedMillis);
   return diff / 60_000L;
  } catch (Exception ignored) {
   return -1;
  }
 }

 static PcStatus parse(String rawJson) throws JSONException {
  if (rawJson == null || rawJson.trim().isEmpty()) {
   throw new JSONException("Empty PC status payload");
  }
  JSONObject root = new JSONObject(rawJson);
  List<ProfileStatus> list = new ArrayList<>();
  JSONArray arr = root.optJSONArray("profiles");
  if (arr != null) {
   for (int i = 0; i < arr.length(); i++) {
    JSONObject item = arr.optJSONObject(i);
    if (item != null) list.add(ProfileStatus.fromJson(item));
   }
  }
  return new PcStatus(
   root.optInt("schema_version", 1),
   root.optString("pc_name", "PC"),
   root.optString("app_version", ""),
   root.optString("updated_at", ""),
   root.optDouble("disk_free_gb", 0.0),
   root.optString("overall_state", "idle"),
   root.optBoolean("paused", false),
   list
  );
 }

 static String buildCommandJson(String command, String issuedAtIso) throws JSONException {
  String normalized = command == null ? "" : command.trim().toLowerCase(Locale.US);
  if (!"sync_now".equals(normalized) && !"pause".equals(normalized) && !"resume".equals(normalized)) {
   throw new IllegalArgumentException("Unsupported PC command: " + command);
  }
  String ts = (issuedAtIso == null || issuedAtIso.isEmpty()) ? Instant.now().toString() : issuedAtIso;
  return new JSONObject()
   .put("command", normalized)
   .put("issued_at", ts)
   .put("source", "android")
   .toString(2);
 }
}
