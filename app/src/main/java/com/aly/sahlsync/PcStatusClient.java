package com.aly.sahlsync;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Fetches _sahl_pc_status.json and writes _sahl_pc_command.json via existing GoogleDriveDrive layer. */
final class PcStatusClient {
 private static final String PREF_FOLDER = "pcStatusFolder";
 private static final String PREF_CACHE = "pcStatusCacheJson";
 private static final String PREF_ACCOUNT = "pcStatusAccountId";
 static final String DEFAULT_FOLDER = "Work_Hub";

 private PcStatusClient() {}

 static String folder(Context context) {
  String value = Store.prefs(context).getString(PREF_FOLDER, DEFAULT_FOLDER);
  return value == null || value.trim().isEmpty() ? DEFAULT_FOLDER : value.trim();
 }

 static void setFolder(Context context, String value) {
  String clean = value == null || value.trim().isEmpty() ? DEFAULT_FOLDER : value.trim();
  Store.prefs(context).edit().putString(PREF_FOLDER, clean).apply();
 }

 static PcStatus cached(Context context) {
  String raw = Store.prefs(context).getString(PREF_CACHE, "");
  if (raw == null || raw.isEmpty()) return null;
  try {
   return PcStatus.parse(raw);
  } catch (Exception ignored) {
   return null;
  }
 }

 static GoogleAuth.Account firstGoogleAccount(Context context) {
  List<GoogleAuth.Account> accounts = GoogleAuth.accounts(context);
  return accounts.isEmpty() ? null : accounts.get(0);
 }

 static GoogleAuth.Account selectedAccount(Context context) {
  List<GoogleAuth.Account> accounts = GoogleAuth.accounts(context);
  if (accounts.isEmpty()) return null;
  String savedId = Store.prefs(context).getString(PREF_ACCOUNT, "");
  if (savedId != null && !savedId.isEmpty()) {
   for (GoogleAuth.Account acc : accounts) {
    if (savedId.equals(acc.id)) return acc;
   }
  }
  return accounts.get(0);
 }

 static void setSelectedAccount(Context context, String accountId) {
  Store.prefs(context).edit().putString(PREF_ACCOUNT, accountId == null ? "" : accountId).apply();
 }

 static PcStatus fetch(Context context) throws Exception {
  GoogleAuth.Account account = selectedAccount(context);
  if (account == null) throw new CloudDrive.AuthRequired("Connect Google Drive first.");
  GoogleDriveDrive drive = new GoogleDriveDrive(context, account.id, "pc_monitor", null);
  String folderId = resolveFolder(drive, folder(context), false);
  if (folderId == null) throw new FileNotFoundException("Status folder not found on Google Drive: " + folder(context));
  CloudDrive.RemoteItem item = drive.item(folderId, PcStatus.STATUS_FILE);
  if (item == null || item.folder) {
   throw new FileNotFoundException("No PC status file found yet in " + folder(context) + ".");
  }
  File tmp = File.createTempFile("sahl_pc_status_", ".json", context.getCacheDir());
  try {
   drive.download(item.id, tmp);
   String raw = readUtf8(tmp);
   PcStatus parsed = PcStatus.parse(raw);
   Store.prefs(context).edit().putString(PREF_CACHE, raw).apply();
   return parsed;
  } finally {
   //noinspection ResultOfMethodCallIgnored
   tmp.delete();
  }
 }

 static void sendCommand(Context context, String command) throws Exception {
  GoogleAuth.Account account = selectedAccount(context);
  if (account == null) throw new CloudDrive.AuthRequired("Connect Google Drive first.");
  String payload = PcStatus.buildCommandJson(command, null);
  GoogleDriveDrive drive = new GoogleDriveDrive(context, account.id, "pc_monitor", null);
  String folderId = resolveFolder(drive, folder(context), true);
  if (folderId == null) throw new IOException("Could not open Google Drive folder: " + folder(context));
  File tmp = File.createTempFile("sahl_pc_cmd_", ".json", context.getCacheDir());
  try {
   try (FileOutputStream out = new FileOutputStream(tmp)) {
    out.write(payload.getBytes(StandardCharsets.UTF_8));
   }
   CloudDrive.RemoteItem existing = drive.item(folderId, PcStatus.COMMAND_FILE);
   if (existing != null && !existing.folder) {
    drive.update(existing, tmp);
   } else {
    drive.upload(folderId, PcStatus.COMMAND_FILE, tmp, null);
   }
  } finally {
   //noinspection ResultOfMethodCallIgnored
   tmp.delete();
  }
 }

 private static String resolveFolder(GoogleDriveDrive drive, String path, boolean create) throws Exception {
  CloudDrive.RemoteItem root = drive.rootFolder();
  String current = root.id;
  String[] parts = path.split("/");
  for (String raw : parts) {
   String seg = raw.trim();
   if (seg.isEmpty()) continue;
   if (create) {
    current = drive.ensureFolder(current, seg);
   } else {
    CloudDrive.RemoteItem next = drive.item(current, seg);
    if (next == null || !next.folder) return null;
    current = next.id;
   }
  }
  return current;
 }

 private static String readUtf8(File file) throws IOException {
  ByteArrayOutputStream out = new ByteArrayOutputStream();
  try (FileInputStream in = new FileInputStream(file)) {
   byte[] buf = new byte[4096];
   int n;
   while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
  }
  return out.toString(StandardCharsets.UTF_8.name());
 }
}
