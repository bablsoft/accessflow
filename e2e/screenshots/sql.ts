// Direct SQL against the e2e stack's Postgres — for the screenshot capture only.
//
// Two things the dashboard shows cannot be produced through the API: history (every row is stamped
// "now", so the trend chart, the heatmap and the tile sparklines would be a single spike) and
// behavioural anomalies (the detector needs a week of baseline windows). The capture therefore
// backdates rows it created itself and inserts the anomaly rows. The Playwright specs never do
// this — they seed through the API only (.claude/patterns/e2e-spec.md).
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const E2E_DIR = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Runs one script through psql inside the stack's postgres container; throws on any error. */
export function runSql(script: string): string {
  const project = process.env.E2E_COMPOSE_PROJECT;
  return execFileSync(
    'docker',
    [
      'compose',
      ...(project ? ['-p', project] : []),
      '-f',
      'docker-compose.e2e.yml',
      'exec',
      '-T',
      'postgres',
      'psql',
      '-U',
      'accessflow',
      '-d',
      'accessflow',
      '-v',
      'ON_ERROR_STOP=1',
      '-q',
    ],
    { cwd: E2E_DIR, input: script, encoding: 'utf8' },
  );
}

/** A SQL string literal. Everything the capture interpolates is its own constant text. */
export function sqlText(value: string): string {
  return `'${value.replace(/'/g, "''")}'`;
}

function uuidLiteral(id: string): string {
  if (!UUID.test(id)) throw new Error(`Not a UUID: ${id}`);
  return `'${id}'::uuid`;
}

export interface Backdate {
  id: string;
  /** Whole days before now. */
  daysAgo: number;
  /** Hour of the (UTC) day the row lands on, so the rows of one day do not share a timestamp. */
  hour: number;
}

function valuesList(rows: Backdate[]): string {
  return rows
    .map((r) => `(${uuidLiteral(r.id)}, ${Math.trunc(r.daysAgo)}, ${Math.trunc(r.hour)})`)
    .join(',\n    ');
}

const SHIFTED = `date_trunc('day', now()) - make_interval(days => v.days_ago) + make_interval(hours => v.hour)`;

/** Moves query requests (and their AI analyses) to earlier days. */
export function backdateQueries(rows: Backdate[]): void {
  if (rows.length === 0) return;
  runSql(`
BEGIN;
CREATE TEMP TABLE capture_backdate (id uuid, days_ago int, hour int) ON COMMIT DROP;
INSERT INTO capture_backdate VALUES
    ${valuesList(rows)};
UPDATE query_requests q
   SET created_at = ${SHIFTED},
       updated_at = ${SHIFTED} + interval '6 minutes',
       execution_started_at = CASE WHEN q.execution_started_at IS NULL THEN NULL
                                   ELSE ${SHIFTED} + interval '5 minutes' END,
       execution_completed_at = CASE WHEN q.execution_completed_at IS NULL THEN NULL
                                     ELSE ${SHIFTED} + interval '6 minutes' END
  FROM capture_backdate v
 WHERE q.id = v.id;
UPDATE ai_analyses a
   SET created_at = ${SHIFTED} + interval '20 seconds'
  FROM capture_backdate v
 WHERE a.query_request_id = v.id;
COMMIT;
`);
}

/** Moves governed API requests to earlier days. */
export function backdateApiRequests(rows: Backdate[]): void {
  if (rows.length === 0) return;
  runSql(`
BEGIN;
CREATE TEMP TABLE capture_backdate (id uuid, days_ago int, hour int) ON COMMIT DROP;
INSERT INTO capture_backdate VALUES
    ${valuesList(rows)};
UPDATE api_requests r
   SET created_at = ${SHIFTED},
       updated_at = ${SHIFTED} + interval '2 minutes'
  FROM capture_backdate v
 WHERE r.id = v.id;
COMMIT;
`);
}

export interface AnomalySeed {
  feature: string;
  score: number;
  observed: number;
  baselineMean: number;
  baselineStddev: number;
  summary: string;
  hoursAgo: number;
}

/** Opens behavioural anomalies on `userId`'s activity against `datasourceId`. */
export function insertAnomalies(userId: string, datasourceId: string, anomalies: AnomalySeed[]): void {
  if (anomalies.length === 0) return;
  const rows = anomalies
    .map(
      (a) => `(gen_random_uuid(), (SELECT organization_id FROM users WHERE id = ${uuidLiteral(userId)}),
     ${uuidLiteral(userId)}, ${uuidLiteral(datasourceId)}, ${sqlText(a.feature)}, ${Number(a.score)},
     ${Number(a.observed)}, ${Number(a.baselineMean)}, ${Number(a.baselineStddev)}, '{}'::jsonb,
     ${sqlText(a.summary)}, 'OPEN',
     now() - make_interval(hours => ${Math.trunc(a.hoursAgo)}),
     now() - make_interval(hours => ${Math.trunc(a.hoursAgo) + 1}),
     now() - make_interval(hours => ${Math.trunc(a.hoursAgo)}))`,
    )
    .join(',\n    ');
  runSql(`
INSERT INTO behavior_anomaly
    (id, organization_id, user_id, datasource_id, feature, score, observed_value, baseline_mean,
     baseline_stddev, detail, ai_summary, status, detected_at, window_start, window_end)
VALUES
    ${rows};
`);
}
