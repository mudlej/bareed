CREATE TABLE crashes (
  package TEXT NOT NULL,
  signature TEXT NOT NULL,
  exception TEXT NOT NULL,
  root_cause TEXT,
  count INTEGER NOT NULL,
  first_seen TEXT NOT NULL,
  last_seen TEXT NOT NULL,
  first_version_code INTEGER,
  first_version_name TEXT,
  last_version_code INTEGER,
  last_version_name TEXT,
  PRIMARY KEY (package, signature)
);

CREATE INDEX crashes_package_count ON crashes (package, count);
CREATE INDEX crashes_last_seen ON crashes (last_seen);

CREATE TABLE reports (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  package TEXT NOT NULL,
  signature TEXT NOT NULL,
  report_id TEXT,
  kind TEXT NOT NULL DEFAULT 'crash',
  received_at TEXT NOT NULL,
  crash_date TEXT,
  version_code INTEGER,
  version_name TEXT,
  android_version TEXT,
  phone_model TEXT,
  map_id TEXT,
  stack_trace TEXT NOT NULL,
  body TEXT NOT NULL
);

CREATE INDEX reports_package_signature_received_at ON reports (package, signature, received_at);
CREATE INDEX reports_received_at ON reports (received_at);

CREATE TABLE seen_reports (
  package TEXT NOT NULL,
  report_id TEXT NOT NULL,
  received_at TEXT NOT NULL,
  PRIMARY KEY (package, report_id)
);

CREATE INDEX seen_reports_received_at ON seen_reports (received_at);

CREATE TABLE package_stats (
  package TEXT PRIMARY KEY,
  stored_reports INTEGER NOT NULL DEFAULT 0,
  crash_groups INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE daily_intake (
  package TEXT NOT NULL,
  day TEXT NOT NULL,
  accepted INTEGER NOT NULL,
  PRIMARY KEY (package, day)
);

CREATE TRIGGER reports_after_insert AFTER INSERT ON reports
BEGIN
  INSERT OR IGNORE INTO package_stats (package, stored_reports, crash_groups)
  VALUES (NEW.package, 0, 0);
  UPDATE package_stats
  SET stored_reports = stored_reports + 1
  WHERE package = NEW.package;
END;

CREATE TRIGGER crashes_after_insert AFTER INSERT ON crashes
BEGIN
  INSERT OR IGNORE INTO package_stats (package, stored_reports, crash_groups)
  VALUES (NEW.package, 0, 0);
  UPDATE package_stats
  SET crash_groups = crash_groups + 1
  WHERE package = NEW.package;
END;

CREATE TRIGGER reports_after_delete AFTER DELETE ON reports
BEGIN
  UPDATE package_stats
  SET stored_reports = CASE WHEN stored_reports > 0 THEN stored_reports - 1 ELSE 0 END
  WHERE package = OLD.package;
END;

CREATE TRIGGER crashes_after_delete AFTER DELETE ON crashes
BEGIN
  UPDATE package_stats
  SET crash_groups = CASE WHEN crash_groups > 0 THEN crash_groups - 1 ELSE 0 END
  WHERE package = OLD.package;
END;
