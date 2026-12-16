CREATE TABLE IF NOT EXISTS shares (
  id TEXT PRIMARY KEY,
  created INTEGER NOT NULL,
  deleted INTEGER NOT NULL DEFAULT 0,
  token TEXT NOT NULL,
  json TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS label_sheets (
  id TEXT PRIMARY KEY,
  json TEXT NOT NULL,
  updated INTEGER NOT NULL
);

-- Today's write count per network for the daily cap; net is sha256(day + network), older days are deleted on each write.
CREATE TABLE IF NOT EXISTS share_writes (
  day TEXT NOT NULL,
  net TEXT NOT NULL,
  n INTEGER NOT NULL,
  PRIMARY KEY (day, net)
);
