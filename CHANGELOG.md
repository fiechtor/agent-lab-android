# Changelog

## [0.5.0](https://github.com/fiechtor/agent-lab-android/compare/v0.4.0...v0.5.0) (2026-12-24)


### Features

* add MCP servers over streamable HTTP ([3bf5701](https://github.com/fiechtor/agent-lab-android/commit/3bf57017761cdb71b5a922c68caa9904c175e70a))
* add MCP servers over streamable HTTP ([11403b0](https://github.com/fiechtor/agent-lab-android/commit/11403b08f85277117485205f146ab110eff129c6)), refs [#48](https://github.com/fiechtor/agent-lab-android/issues/48)
* add workspace inbox, outbox and All files access ([18291d6](https://github.com/fiechtor/agent-lab-android/commit/18291d6e1caaa149e09b8f5542cb3ad9e36c1cdc))
* add workspace inbox, outbox and All files access ([#43](https://github.com/fiechtor/agent-lab-android/issues/43)) ([094f7c4](https://github.com/fiechtor/agent-lab-android/commit/094f7c4ffebd4912fba7d64bdf0614d13b760b85))


### Bug Fixes

* address second review of workspaces and files ([#43](https://github.com/fiechtor/agent-lab-android/issues/43)) ([f53f15a](https://github.com/fiechtor/agent-lab-android/commit/f53f15a92db91edc777555cf14ce10c466473a4b))
* allow only the Authorization header for MCP servers ([c719cde](https://github.com/fiechtor/agent-lab-android/commit/c719cdef5cac0b99650859daea28c660fc6a1fd3))
* close remaining MCP review findings ([e56445d](https://github.com/fiechtor/agent-lab-android/commit/e56445da36f3f6c3e8c78b08bff999866e080517))
* close review gaps in MCP servers ([1f00c5f](https://github.com/fiechtor/agent-lab-android/commit/1f00c5f383008565f08ffa4709ae1421c662cb3d))
* harden workspace inbox and outbox copies ([#43](https://github.com/fiechtor/agent-lab-android/issues/43)) ([567a6e7](https://github.com/fiechtor/agent-lab-android/commit/567a6e76360343e894d54cba81c4211ce8dfc47b))
* keep profile export folders and outbox change state ([#43](https://github.com/fiechtor/agent-lab-android/issues/43)) ([f77625d](https://github.com/fiechtor/agent-lab-android/commit/f77625d496ee4512c2c4174d8570f761a244d746))
* retry loading settings after a failed load instead of sharing the empty fallback ([#43](https://github.com/fiechtor/agent-lab-android/issues/43)) ([6bfe8f0](https://github.com/fiechtor/agent-lab-android/commit/6bfe8f08089707d1ba702f467baf716022d1b378))

## [0.4.0](https://github.com/fiechtor/agent-lab-android/compare/v0.3.0...v0.4.0) (2026-12-23)


### Features

* add the ask tool, todo line and session tools ([5e5ca7a](https://github.com/fiechtor/agent-lab-android/commit/5e5ca7a0d06cded8af8f681cf9fa822113953e5b))
* add the ask tool, todo line and session tools ([#42](https://github.com/fiechtor/agent-lab-android/issues/42)) ([a05c98f](https://github.com/fiechtor/agent-lab-android/commit/a05c98fda50ff52edb9fa0193af59b37c3e095be))
* keep sessions running with a foreground service and notifications ([521681c](https://github.com/fiechtor/agent-lab-android/commit/521681c805b675d2f33808de5ae4e6af13cc7cf6))
* keep sessions running with a foreground service and notifications ([9759a2c](https://github.com/fiechtor/agent-lab-android/commit/9759a2cc4713e11070d4c64ef928bd7f075ebe2d))
* wire ask, todo and session tools into running sessions ([05ba797](https://github.com/fiechtor/agent-lab-android/commit/05ba797c65c207a3b6063dbabdb49d4c55209a0c))


### Bug Fixes

* declare wake lock permission ([d9d857d](https://github.com/fiechtor/agent-lab-android/commit/d9d857d189ffb60b7ea0b4fe1341662a4b7c66c4))
* harden background sessions and notifications ([8d42f35](https://github.com/fiechtor/agent-lab-android/commit/8d42f359db7625a7b86058f87e91c96f3a4eb404))
* hold wake lock, refresh waiting notification and write engine files atomically ([de2f29d](https://github.com/fiechtor/agent-lab-android/commit/de2f29d133f01c03196cde60b95fe047b12f1247))
* split long session parts, gate the todo extension, show its licence ([#42](https://github.com/fiechtor/agent-lab-android/issues/42)) ([f67a816](https://github.com/fiechtor/agent-lab-android/commit/f67a816ebaddcd28817a7fb8ddfc4ab7fa7c960f))

## [0.3.0](https://github.com/fiechtor/agent-lab-android/compare/v0.2.0...v0.3.0) (2026-12-23)


### Features

* add grants, gate, confirmations and rules ([#40](https://github.com/fiechtor/agent-lab-android/issues/40)) ([8d8fab0](https://github.com/fiechtor/agent-lab-android/commit/8d8fab0c7dd5ba5710069f82192ae22b2b38bead))
* add grants, gate, confirmations and rules ([#40](https://github.com/fiechtor/agent-lab-android/issues/40)) ([464f7a4](https://github.com/fiechtor/agent-lab-android/commit/464f7a49fa236c4a757657a211a4dae1e169165c))
* add provider list, profile records and legacy upgrade ([#38](https://github.com/fiechtor/agent-lab-android/issues/38)) ([87821f0](https://github.com/fiechtor/agent-lab-android/commit/87821f052bfacbff557be0bad610fa468a38fbf3))
* add providers and profiles ([#38](https://github.com/fiechtor/agent-lab-android/issues/38)) ([c1ed5ab](https://github.com/fiechtor/agent-lab-android/commit/c1ed5ab52f1089b58e1446afd808f40ada2115e3))
* add saved sessions and quarantine ([#39](https://github.com/fiechtor/agent-lab-android/issues/39)) ([75c0a63](https://github.com/fiechtor/agent-lab-android/commit/75c0a6360481e3ead7768d0bdd8fbe690cff98ac))
* save sessions and quarantine deleted profiles and sessions ([#39](https://github.com/fiechtor/agent-lab-android/issues/39)) ([420d2ad](https://github.com/fiechtor/agent-lab-android/commit/420d2ad9bb2178ad46037cc5fcbfaafa5f2a61d8))


### Bug Fixes

* address the review of saved sessions and quarantine ([#39](https://github.com/fiechtor/agent-lab-android/issues/39)) ([6bf3386](https://github.com/fiechtor/agent-lab-android/commit/6bf3386c031a3196c4dd5e3691347ee2ab8b1f8d))
* address the second review of sessions and quarantine ([#39](https://github.com/fiechtor/agent-lab-android/issues/39)) ([9559cd4](https://github.com/fiechtor/agent-lab-android/commit/9559cd4ceb7f6026b239f90388b9efa7da4faaba))
* confine file tools to the workspace and share confirmation logic ([#40](https://github.com/fiechtor/agent-lab-android/issues/40)) ([912845e](https://github.com/fiechtor/agent-lab-android/commit/912845e3220638cb4abe4dd85bf75795cc7192f7))
* move quarantine entries with an atomic rename ([#39](https://github.com/fiechtor/agent-lab-android/issues/39)) ([ae19c55](https://github.com/fiechtor/agent-lab-android/commit/ae19c550210a171260599cbd4e0cd0485f867016))
* persist key errors and commit store writes atomically ([#38](https://github.com/fiechtor/agent-lab-android/issues/38)) ([7d0fb4c](https://github.com/fiechtor/agent-lab-android/commit/7d0fb4c4d6ab2bbd4626600fa656feea6b1358fd))

## [0.2.0](https://github.com/fiechtor/agent-lab-android/compare/v0.1.1...v0.2.0) (2026-12-23)


### Features

* move to Pi-Bolt 1.6.0 ([7ba2ec6](https://github.com/fiechtor/agent-lab-android/commit/7ba2ec6ab08abf1fb4040539f690ade8846331e3))
* move to Pi-Bolt 1.6.0 ([7ba9825](https://github.com/fiechtor/agent-lab-android/commit/7ba9825ea23805ef6591bbef727bf39a08ebfc3f))


### Bug Fixes

* hash both files for the download cache, correct the README ([64d49c7](https://github.com/fiechtor/agent-lab-android/commit/64d49c76f1dab744fd90a5976287a47fddb05d6a))
