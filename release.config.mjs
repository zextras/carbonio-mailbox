/*
 * SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

/**
 * @type {import('semantic-release').GlobalConfig}
 */
export default {
  branches: [
    { name: 'release/v4.36.x', range: '4.36.x' },
    { name: 'release/v4.40.x', range: '4.40.x' },
    'main'
  ],
  tagFormat: "v${version}",
  plugins: [
    [
      '@semantic-release/commit-analyzer',
      {
        preset: 'conventionalcommits',
        releaseRules: [
          // enable release also for refactor and build commits
          { breaking: true, release: 'major' },
          { type: 'refactor', release: 'patch' },
          { type: 'build', release: 'patch' },
          { type: 'ci', release: 'patch' },
          { type: 'chore', 'scope': 'release', 'release': false},
          { type: 'perf', release: 'patch' }
        ]
      }
    ],
    [
      '@semantic-release/release-notes-generator',
      {
        preset: 'conventionalcommits',
        presetConfig: {
          // see https://github.com/conventional-changelog/conventional-changelog-config-spec/blob/master/versions/2.2.0/README.md#types
          types: [
            {
              type: 'feat',
              section: 'Features',
              hidden: false
            },
            {
              type: 'fix',
              section: 'Bug Fixes',
              hidden: false
            },
            {
              type: 'refactor',
              section: 'Other changes',
              hidden: false
            },
            {
              type: 'perf',
              section: 'Other changes',
              hidden: false
            },
            {
              type: 'build',
              section: 'Other changes',
              hidden: false
            },
            {
              type: 'ci',
              section: 'Other changes',
              hidden: false
            }
          ]
        }
      }
    ],
    [
      "@semantic-release/exec",
      {
        "prepareCmd": "sed -i 's|<revision>.*</revision>|<revision>${nextRelease.version}</revision>|' pom.xml && sed -i 's/^pkgver=.*/pkgver=\"${nextRelease.version}\"/' packages/**/PKGBUILD && sed -i 's|^otel.service.version=.*|otel.service.version=${nextRelease.version}|' packages/**/otel.properties"
      }
    ],
    [
      '@semantic-release/git',
      {
        assets: ['pom.xml', 'packages/**/PKGBUILD', 'packages/**/otel.properties'],
        message: 'chore(release): ${nextRelease.version} [skip ci]'
      }
    ],
    '@semantic-release/github'
  ]
};
