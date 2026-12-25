# Changelog

## [0.9.0](https://github.com/fiechtor/agent-lab-android/compare/v0.8.0...v0.9.0) (2026-12-25)


### Features

* group a turn's tool calls and thinking in the chat ([70b6bd1](https://github.com/fiechtor/agent-lab-android/commit/70b6bd1feafb12fae470c8c05090ae518962c95d))
* group a turn's tool calls and thinking in the chat ([#95](https://github.com/fiechtor/agent-lab-android/issues/95)) ([d3ba8a0](https://github.com/fiechtor/agent-lab-android/commit/d3ba8a0665cfc240c74fa1b3b9d2ee3d53ed7b01))
* render assistant replies as Markdown ([8f3d7f4](https://github.com/fiechtor/agent-lab-android/commit/8f3d7f46aba4b826a13aee29227a599003eaaa91))
* render assistant replies as Markdown ([#94](https://github.com/fiechtor/agent-lab-android/issues/94)) ([5184ca8](https://github.com/fiechtor/agent-lab-android/commit/5184ca8e8f76c2c3ff41e4b7cf2bd2ef157a32c6))


### Bug Fixes

* address review findings on Markdown replies ([#94](https://github.com/fiechtor/agent-lab-android/issues/94)) ([f457567](https://github.com/fiechtor/agent-lab-android/commit/f457567570ea91151965fca1aec1368eb6232289))
* default the thinking level to off and send no reasoning field for it ([4c59681](https://github.com/fiechtor/agent-lab-android/commit/4c596810d4e5135595e69848f4ce39c2dfb059dd))
* default the thinking level to off and send no reasoning field for it ([#96](https://github.com/fiechtor/agent-lab-android/issues/96)) ([d9279c1](https://github.com/fiechtor/agent-lab-android/commit/d9279c1bcf79fe1b6fd052df1921ea8853fc0b4d))
* keep a chosen thinking level when a proposal-deleted profile is restored ([#96](https://github.com/fiechtor/agent-lab-android/issues/96)) ([64731aa](https://github.com/fiechtor/agent-lab-android/commit/64731aa74dcdd3a3ff16b5cc1fc747587a00d2c3))
* keep balanced brackets in bare URLs and clarify tests ([#94](https://github.com/fiechtor/agent-lab-android/issues/94)) ([bfafcc9](https://github.com/fiechtor/agent-lab-android/commit/bfafcc96df9bd509d3a93d5c14c33a6a5bb559f0))
* make profile thinking level reach the provider ([#96](https://github.com/fiechtor/agent-lab-android/issues/96)) ([1caf5f0](https://github.com/fiechtor/agent-lab-android/commit/1caf5f0858dd8ff1f2ecd529d5fc991560bb9782))
* mark an unfound phone target and a non-Builder call as refused ([#95](https://github.com/fiechtor/agent-lab-android/issues/95)) ([5fa85eb](https://github.com/fiechtor/agent-lab-android/commit/5fa85eb1a90be8ab71676129f461005ee60994b0))
* mark bundled models as reasoning-capable so thinking level takes effect ([#96](https://github.com/fiechtor/agent-lab-android/issues/96)) ([fbf0aa2](https://github.com/fiechtor/agent-lab-android/commit/fbf0aa278ff69d5cf8ad1a291218947476df9b0a))
* open a step's line and thinking on tap ([#95](https://github.com/fiechtor/agent-lab-android/issues/95)) ([96b9708](https://github.com/fiechtor/agent-lab-android/commit/96b9708e046b90a4d9f49d6f80561e793eaa95e4))

## [0.8.0](https://github.com/fiechtor/agent-lab-android/compare/v0.7.0...v0.8.0) (2026-12-24)


### Features

* add extension manifests, settings, test runs and versions ([#54](https://github.com/fiechtor/agent-lab-android/issues/54)) ([923775a](https://github.com/fiechtor/agent-lab-android/commit/923775ac2a50d5c921b667f0def82239cb322290))
* add extensions with manifests, settings, test runs and versions ([#54](https://github.com/fiechtor/agent-lab-android/issues/54)) ([0cd59b1](https://github.com/fiechtor/agent-lab-android/commit/0cd59b198a312879e0aacac024031384c8d7f4c7))


### Bug Fixes

* cancel pending extension test prompts when the screen closes ([#54](https://github.com/fiechtor/agent-lab-android/issues/54)) ([67e5dc8](https://github.com/fiechtor/agent-lab-android/commit/67e5dc81e8ee55c985856f4e5354dcb20b1fcae9))
* harden extension approvals, test runs and settings ([#54](https://github.com/fiechtor/agent-lab-android/issues/54)) ([48350bb](https://github.com/fiechtor/agent-lab-android/commit/48350bb5b33d7758a3499f9df2fdfaa050973dad))
* keep extension settings across restarts and sanitize test names ([#54](https://github.com/fiechtor/agent-lab-android/issues/54)) ([f151de6](https://github.com/fiechtor/agent-lab-android/commit/f151de69eaf3db65955b3e25b7a5fae0c142cc1f))
* mark newly added required extension settings on approval and sync restore ([#54](https://github.com/fiechtor/agent-lab-android/issues/54)) ([7fe7d8a](https://github.com/fiechtor/agent-lab-android/commit/7fe7d8a469532ffd6e5361d48e7711257e32b835))
* restart sessions using an extension after its settings change ([#54](https://github.com/fiechtor/agent-lab-android/issues/54)) ([02022a6](https://github.com/fiechtor/agent-lab-android/commit/02022a644ba8bc5c9061f88f95aad38ae7762d49))

## [0.7.0](https://github.com/fiechtor/agent-lab-android/compare/v0.6.0...v0.7.0) (2026-12-24)


### Features

* add notification, calendar, contacts and SMS phone tools ([0d29dd5](https://github.com/fiechtor/agent-lab-android/commit/0d29dd5989fd4e7dae29bcc457321047e9054540))
* add the built-in Builder, skill approvals and profile proposals ([#53](https://github.com/fiechtor/agent-lab-android/issues/53)) ([2f16955](https://github.com/fiechtor/agent-lab-android/commit/2f16955c387984349c8c094b5ff5c4250909f538))
* add the built-in Builder, skill approvals and profile proposals ([#53](https://github.com/fiechtor/agent-lab-android/issues/53)) ([0e841e1](https://github.com/fiechtor/agent-lab-android/commit/0e841e1524e5dfbb2acf42393e86084703829fb0))
* add voice mode bar, hands-free view and spoken confirmations ([7f66b88](https://github.com/fiechtor/agent-lab-android/commit/7f66b8880f4c1255c3e3743d6d92fb78acf71add))


### Bug Fixes

* address Builder review findings ([#53](https://github.com/fiechtor/agent-lab-android/issues/53)) ([f3305ae](https://github.com/fiechtor/agent-lab-android/commit/f3305ae79d5101e0b9f988eb357c4434b907cb7d))
* check Builder skill readability off the UI thread ([#53](https://github.com/fiechtor/agent-lab-android/issues/53)) ([ad777e5](https://github.com/fiechtor/agent-lab-android/commit/ad777e56e273976ec3c4b1a534e7c90cf1cf8a87))
* clarify missing recognizer and clear stale voice captions ([#50](https://github.com/fiechtor/agent-lab-android/issues/50)) ([fd86882](https://github.com/fiechtor/agent-lab-android/commit/fd8688299264b2b231852406e9e88774e057f90d))
* refuse notification screen actions from the background ([#45](https://github.com/fiechtor/agent-lab-android/issues/45)) ([f8af65f](https://github.com/fiechtor/agent-lab-android/commit/f8af65f9a375e1476fc8a1afdfac1a7d23faeefd))
* refuse unreadable Builder skill files and keep saved pending files ([#53](https://github.com/fiechtor/agent-lab-android/issues/53)) ([7e6e851](https://github.com/fiechtor/agent-lab-android/commit/7e6e851faf13d25681111eb1e9e930d1167429e8))
* show repeating event duration and keep multiline notification text ([#45](https://github.com/fiechtor/agent-lab-android/issues/45)) ([0dafb11](https://github.com/fiechtor/agent-lab-android/commit/0dafb11a364c63f3daac036b77a2fe8a9c27cdf2))

## [0.6.0](https://github.com/fiechtor/agent-lab-android/compare/v0.5.0...v0.6.0) (2026-12-24)


### Features

* add alarm, location, phone control and web phone tools ([#46](https://github.com/fiechtor/agent-lab-android/issues/46)) ([1d4029f](https://github.com/fiechtor/agent-lab-android/commit/1d4029febe8417b31f1497b4536dcfb7bf4600e0))
* add alarm, location, phone control and web phone tools ([#46](https://github.com/fiechtor/agent-lab-android/issues/46)) ([ee5b147](https://github.com/fiechtor/agent-lab-android/commit/ee5b14735d5cc97386757f6abdeda9f053baa162))
* add bash grant and cc-safety-net shell guard ([b4c7e85](https://github.com/fiechtor/agent-lab-android/commit/b4c7e85a729eaa64a7cd025b8c12a4915bdebf62))
* add bash grant and cc-safety-net shell guard ([#47](https://github.com/fiechtor/agent-lab-android/issues/47)) ([ba746cd](https://github.com/fiechtor/agent-lab-android/commit/ba746cd1f6abff461857c9b79d759a100af27cc9))
* add skills and their approval store ([#52](https://github.com/fiechtor/agent-lab-android/issues/52)) ([e50258b](https://github.com/fiechtor/agent-lab-android/commit/e50258b9273cf4a977b89f68f0fe41bd322e31c1))
* complete profile launch, Wake Router and shortcuts ([#49](https://github.com/fiechtor/agent-lab-android/issues/49)) ([59316ee](https://github.com/fiechtor/agent-lab-android/commit/59316ee4476682c08a622402a405e73a8b831ed9))
* launch a profile by name and shortcuts ([#49](https://github.com/fiechtor/agent-lab-android/issues/49)) ([0b76c9b](https://github.com/fiechtor/agent-lab-android/commit/0b76c9b19d7bc1ac30452ea2f9d80f676d9b6dec))
* launch profiles by name, Wake Router and shortcuts ([#49](https://github.com/fiechtor/agent-lab-android/issues/49)) ([8e23071](https://github.com/fiechtor/agent-lab-android/commit/8e23071ee43c8fcbd508c6a847cb7e53f4e5ea13))
* phone tool bridge and Your files ([#44](https://github.com/fiechtor/agent-lab-android/issues/44)) ([c41e45f](https://github.com/fiechtor/agent-lab-android/commit/c41e45fafdb30ca646d9ec1ec8048cbe2c724332))
* phone tool bridge and Your files tools ([261f315](https://github.com/fiechtor/agent-lab-android/commit/261f315a91dadf3174e5c55a3cbd8de48fbdf580))
* ship licence notices for the bundled libraries ([#44](https://github.com/fiechtor/agent-lab-android/issues/44)) ([e8570b9](https://github.com/fiechtor/agent-lab-android/commit/e8570b9129806cebc972095bcdc1846e914a8398))
* skills and their approval ([#52](https://github.com/fiechtor/agent-lab-android/issues/52)) ([6578a60](https://github.com/fiechtor/agent-lab-android/commit/6578a60ff57a12293d463e03eb4e31634346f6da))


### Bug Fixes

* close phone tool bridge review findings ([#44](https://github.com/fiechtor/agent-lab-android/issues/44)) ([b30b71f](https://github.com/fiechtor/agent-lab-android/commit/b30b71f9efeea3dad221cfc3340bc2f1081a89d7))
* default web phone tools to Ask and show the address or query ([#46](https://github.com/fiechtor/agent-lab-android/issues/46)) ([3b0fe76](https://github.com/fiechtor/agent-lab-android/commit/3b0fe76c7790ae97450506d0bf27370e727f6ee6))
* give profile shortcuts the app icon ([#49](https://github.com/fiechtor/agent-lab-android/issues/49)) ([43f67cd](https://github.com/fiechtor/agent-lab-android/commit/43f67cdb70a9cb982b0acce27fa530154610c8ac))
* harden shell guard payload and protected paths ([#47](https://github.com/fiechtor/agent-lab-android/issues/47)) ([bdbd27d](https://github.com/fiechtor/agent-lab-android/commit/bdbd27d9f138e52b2c9fa616f9fd5d307a057065))
* keep Deny in place, guard later profiles and hide MCP tokens from bash ([#47](https://github.com/fiechtor/agent-lab-android/issues/47)) ([9dc220e](https://github.com/fiechtor/agent-lab-android/commit/9dc220e247b6a7191f6968b5bf7c6eba696caf41))
* keep tool descriptions clear of the grant chips ([#44](https://github.com/fiechtor/agent-lab-android/issues/44)) ([fe91bf2](https://github.com/fiechtor/agent-lab-android/commit/fe91bf27ace5321f21a20d0b1920372694820745))
* keep Wake Router prompts with their history and the app in Recents ([#49](https://github.com/fiechtor/agent-lab-android/issues/49)) ([7a166d0](https://github.com/fiechtor/agent-lab-android/commit/7a166d0e3020509387dce34d8f7397281f0d751a))
* let probe.sh build a ref without a library list ([#44](https://github.com/fiechtor/agent-lab-android/issues/44)) ([54dc718](https://github.com/fiechtor/agent-lab-android/commit/54dc718e907327e0457d45df6e26383334cbe530))
* let sessions read their picked skills and close skill review findings ([#52](https://github.com/fiechtor/agent-lab-android/issues/52)) ([22647d0](https://github.com/fiechtor/agent-lab-android/commit/22647d05acb24fa75456f36254c823c70b24912e))
* prevent launch replay and queue launches while locked ([#49](https://github.com/fiechtor/agent-lab-android/issues/49)) ([8e1bae5](https://github.com/fiechtor/agent-lab-android/commit/8e1bae5a2b341221f56e3502cf4f944394f9c422))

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
