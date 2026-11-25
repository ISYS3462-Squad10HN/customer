import { appendFileSync } from 'node:fs';

const { API_TOKEN, GITHUB_API_URL, GITHUB_REPOSITORY_OWNER, GITHUB_SHA, OWNER_TYPE, PACKAGE_NAME } = process.env;
const scope = OWNER_TYPE === 'Organization' ? 'orgs' : 'users';
const base = GITHUB_API_URL + '/' + scope + '/' + encodeURIComponent(GITHUB_REPOSITORY_OWNER) +
  '/packages/container/' + encodeURIComponent(PACKAGE_NAME) + '/versions?per_page=100';

let digest = '';
for (let url = base; url && !digest;) {
  const response = await fetch(url, { headers: { Authorization: 'Bearer ' + API_TOKEN, Accept: 'application/vnd.github+json' } });
  if (response.status === 404) break;
  if (!response.ok) throw new Error('Could not read verified image versions: HTTP ' + response.status);
  const versions = await response.json();
  const match = versions.find(version => version.metadata?.container?.tags?.includes('git-' + GITHUB_SHA));
  if (match) {
    if (!/^sha256:[0-9a-f]{64}$/.test(match.name)) throw new Error('The reusable image has an invalid registry digest.');
    digest = match.name;
  }
  url = response.headers.get('link')?.match(/<([^>]+)>; rel="next"/)?.[1];
}
appendFileSync(process.env.GITHUB_OUTPUT, 'digest=' + digest + '\n');
console.log(digest ? 'Found a release-verified image for this commit.' : 'A component build is required.');
