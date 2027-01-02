// The one definition of where an engine plugin jar is published (issue #1880): a GitHub Release per
// engine version, tagged engine-<engine>-<version>. Shared by validate-connectors.mjs and
// publish-engine-releases.mjs so a manifest cannot point anywhere the release does not publish to.
const ENGINE_JAR = /^accessflow-engine-([a-z0-9]+)-(\d+\.\d+\.\d+)-all\.jar$/;
const RELEASE_URL = /^https:\/\/github\.com\/(bablsoft\/accessflow)\/releases\/download\/(engine-([a-z0-9]+)-(\d+\.\d+\.\d+))\/([^/]+)$/;

export const isEngineJar = (fileName) => /^accessflow-engine-/.test(fileName ?? '');

/** {repo, tag, engine, version, fileName}, or null when the URL is not an engine release asset. */
export function parseEngineReleaseUrl(url) {
  const m = RELEASE_URL.exec(url ?? '');
  return m ? { repo: m[1], tag: m[2], engine: m[3], version: m[4], fileName: m[5] } : null;
}

/** What is wrong with an engine driver's url/fileName pair, or null when they agree. */
export function engineReleaseProblem({ url, fileName }) {
  const jar = ENGINE_JAR.exec(fileName ?? '');
  if (!jar) return `engine fileName "${fileName}" must be accessflow-engine-<engine>-<x.y.z>-all.jar`;
  const expected = `https://github.com/bablsoft/accessflow/releases/download/engine-${jar[1]}-${jar[2]}/${fileName}`;
  return url === expected ? null : `engine url must be ${expected} (got ${url})`;
}
