package com.aly.sahlsync;

/** Pure evaluation of the persisted folder permissions required by a sync direction. */
final class SyncHealthCheck {
 enum GrantStatus { OK, MISSING_READ, MISSING_WRITE, UNAVAILABLE }

 private SyncHealthCheck() {}

 static GrantStatus folderGrant(SyncDirection direction, boolean read, boolean write, boolean available) {
  if (!read) return GrantStatus.MISSING_READ;
  if (direction != SyncDirection.UPLOAD && !write) return GrantStatus.MISSING_WRITE;
  return available ? GrantStatus.OK : GrantStatus.UNAVAILABLE;
 }
}
