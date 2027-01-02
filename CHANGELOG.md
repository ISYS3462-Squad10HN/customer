# Changelog

All notable changes to each Customer Portal component are listed here. Each component has its own section, newest tag first, and each list starts at that component's first tag. A pull request that changed several components appears under each of them. The group names follow the release pages and the layout follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Tags have the form `component/vX.Y.Z`. Regenerate this file with `node scripts/release/refresh-changelog.mjs --write` after publishing a release. Verify without writing using `node scripts/release/refresh-changelog.mjs --check`.

## identity-service

### [identity-service/v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/compare/identity-service/v0.0.4...identity-service/v0.1.0) - 2027-01-01

19 pull requests changed this component since [identity-service/v0.0.4...identity-service/v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/compare/identity-service/v0.0.4...identity-service/v0.1.0).

#### Added
- reset a forgotten password using an emailed link (#19) ([#279](https://github.com/ISYS3462-Squad10HN/customer/pull/279))
- generate release notes and record the published image (#319) ([#320](https://github.com/ISYS3462-Squad10HN/customer/pull/320))
- send private activation and password reset emails (#281, #19) ([#324](https://github.com/ISYS3462-Squad10HN/customer/pull/324))
- sign in and register with Google SSO (#20) ([#325](https://github.com/ISYS3462-Squad10HN/customer/pull/325))
- let customers read and edit their own profile (#102) ([#397](https://github.com/ISYS3462-Squad10HN/customer/pull/397))
- move an account when its new country belongs to the other shard (#97) ([#450](https://github.com/ISYS3462-Squad10HN/customer/pull/450))
- tell a Google visitor that the email already has an account (#20) ([#469](https://github.com/ISYS3462-Squad10HN/customer/pull/469))
- let customers upload a profile picture (#102) ([#487](https://github.com/ISYS3462-Squad10HN/customer/pull/487))
- isolate Production Stripe sandbox checkout ([#533](https://github.com/ISYS3462-Squad10HN/customer/pull/533))

#### Dependencies
- pin Kafka Snappy JNI to 1.1.10.12 (#207) ([#345](https://github.com/ISYS3462-Squad10HN/customer/pull/345))
- bump the maven-non-major group with 4 updates ([#354](https://github.com/ISYS3462-Squad10HN/customer/pull/354))
- bump at.yawk.lz4:lz4-java from 1.16.0 to 1.17.0 in the maven-non-major group ([#471](https://github.com/ISYS3462-Squad10HN/customer/pull/471))
- bump org.xerial.snappy:snappy-java from 1.1.10.12 to 1.1.10.13 ([#473](https://github.com/ISYS3462-Squad10HN/customer/pull/473))

#### Fixed
- patch shared compression and Registry dependency vulnerabilities (#205) ([#338](https://github.com/ISYS3462-Squad10HN/customer/pull/338))
- avoid machine hostname lookups for account mail (#281) ([#374](https://github.com/ISYS3462-Squad10HN/customer/pull/374))
- hash only a few passwords at once (#427) ([#467](https://github.com/ISYS3462-Squad10HN/customer/pull/467))
- prepare backward-compatible registry client images (#388) ([#501](https://github.com/ISYS3462-Squad10HN/customer/pull/501))

Internal changes (build, chore, CI, docs, refactor, style, test): #348, #349.

### [identity-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/identity-service/v0.0.3...identity-service/v0.0.4) - 2026-12-22

1 pull request changed this component since [identity-service/v0.0.3...identity-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/identity-service/v0.0.3...identity-service/v0.0.4).

#### Dependencies
- use patched Tomcat for servlet services (#321) ([#322](https://github.com/ISYS3462-Squad10HN/customer/pull/322))

### [identity-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/identity-service/v0.0.2...identity-service/v0.0.3) - 2026-12-21

1 pull request changed this component since [identity-service/v0.0.2...identity-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/identity-service/v0.0.2...identity-service/v0.0.3).

#### Added
- bound login failures by destination (#95) ([#277](https://github.com/ISYS3462-Squad10HN/customer/pull/277))

### [identity-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/commits/identity-service/v0.0.2) - 2026-12-20

First tagged release of this component. See the [commits up to identity-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/commits/identity-service/v0.0.2).

## discovery-service

### [discovery-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/discovery-service/v0.0.3...discovery-service/v0.0.4) - 2026-12-22

1 pull request changed this component since [discovery-service/v0.0.3...discovery-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/discovery-service/v0.0.3...discovery-service/v0.0.4).

#### Dependencies
- use patched Tomcat for servlet services (#321) ([#322](https://github.com/ISYS3462-Squad10HN/customer/pull/322))

### [discovery-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/discovery-service/v0.0.2...discovery-service/v0.0.3) - 2026-12-21

2 pull requests changed this component since [discovery-service/v0.0.2...discovery-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/discovery-service/v0.0.2...discovery-service/v0.0.3).

#### Added
- add gated full-text search and preserve ranked pages (#104) ([#297](https://github.com/ISYS3462-Squad10HN/customer/pull/297))

#### Fixed
- route anonymous provider searches with bounded deadlines (#113) ([#310](https://github.com/ISYS3462-Squad10HN/customer/pull/310))

### [discovery-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/commits/discovery-service/v0.0.2) - 2026-12-20

First tagged release of this component. See the [commits up to discovery-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/commits/discovery-service/v0.0.2).

## commerce-service

### [commerce-service/v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/compare/commerce-service/v0.0.4...commerce-service/v0.1.0) - 2027-01-01

30 pull requests changed this component since [commerce-service/v0.0.4...commerce-service/v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/compare/commerce-service/v0.0.4...commerce-service/v0.1.0).

#### Added
- recover checkout across reloads and explain unavailable order states (#174) ([#284](https://github.com/ISYS3462-Squad10HN/customer/pull/284))
- generate release notes and record the published image (#319) ([#320](https://github.com/ISYS3462-Squad10HN/customer/pull/320))
- bring the reviewed booking and payment stack into main (#96) ([#331](https://github.com/ISYS3462-Squad10HN/customer/pull/331))
- exchange bookings with the Provider Portal over Kafka (#369) ([#370](https://github.com/ISYS3462-Squad10HN/customer/pull/370))
- book partner stays through the PMS over Kafka (#76) ([#379](https://github.com/ISYS3462-Squad10HN/customer/pull/379))
- book partner stays priced and paid by the hotel (#76) ([#384](https://github.com/ISYS3462-Squad10HN/customer/pull/384))
- run payments and Premium without the demo (#90) ([#385](https://github.com/ISYS3462-Squad10HN/customer/pull/385))
- flag refunds still unconfirmed after 24 hours (#78) ([#387](https://github.com/ISYS3462-Squad10HN/customer/pull/387))
- separate the escrow steps in Stripe test mode ([#446](https://github.com/ISYS3462-Squad10HN/customer/pull/446))
- let providers set up their payout account ([#455](https://github.com/ISYS3462-Squad10HN/customer/pull/455))
- send booking, refund and Premium notices over Kafka ([#459](https://github.com/ISYS3462-Squad10HN/customer/pull/459))
- check Premium with Commerce over Kafka (#90, #105) ([#460](https://github.com/ISYS3462-Squad10HN/customer/pull/460))
- tell Reviews about confirmed and cancelled stays (#93, #100) ([#461](https://github.com/ISYS3462-Squad10HN/customer/pull/461))
- reuse Stripe test-card checkout for normal Premium (#90) ([#529](https://github.com/ISYS3462-Squad10HN/customer/pull/529))
- enable authenticated PMS fixture journeys (#535) ([#536](https://github.com/ISYS3462-Squad10HN/customer/pull/536))

#### Dependencies
- pin Kafka Snappy JNI to 1.1.10.12 (#207) ([#345](https://github.com/ISYS3462-Squad10HN/customer/pull/345))
- bump the maven-non-major group with 4 updates ([#354](https://github.com/ISYS3462-Squad10HN/customer/pull/354))
- bump com.stripe:stripe-java from 34.2.0 to 35.0.0 ([#355](https://github.com/ISYS3462-Squad10HN/customer/pull/355))
- bump at.yawk.lz4:lz4-java from 1.16.0 to 1.17.0 in the maven-non-major group ([#471](https://github.com/ISYS3462-Squad10HN/customer/pull/471))
- bump org.xerial.snappy:snappy-java from 1.1.10.12 to 1.1.10.13 ([#473](https://github.com/ISYS3462-Squad10HN/customer/pull/473))

#### Fixed
- reconcile lost captures and expire unsent checkout claims (#96) ([#283](https://github.com/ISYS3462-Squad10HN/customer/pull/283))
- patch shared compression and Registry dependency vulnerabilities (#205) ([#338](https://github.com/ISYS3462-Squad10HN/customer/pull/338))
- send price requests when the local relay is on ([#451](https://github.com/ISYS3462-Squad10HN/customer/pull/451))
- recover signed checkout after payment interruption (#174, #96) ([#486](https://github.com/ISYS3462-Squad10HN/customer/pull/486))
- prepare backward-compatible registry client images (#388) ([#501](https://github.com/ISYS3462-Squad10HN/customer/pull/501))
- quote new demo room bookings in USD (#521) ([#522](https://github.com/ISYS3462-Squad10HN/customer/pull/522))
- require USD for fresh PMS quotes (#203) ([#530](https://github.com/ISYS3462-Squad10HN/customer/pull/530))

Internal changes (build, chore, CI, docs, refactor, style, test): #348, #349, #358.

### [commerce-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/commerce-service/v0.0.3...commerce-service/v0.0.4) - 2026-12-22

1 pull request changed this component since [commerce-service/v0.0.3...commerce-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/commerce-service/v0.0.3...commerce-service/v0.0.4).

#### Dependencies
- use patched Tomcat for servlet services (#321) ([#322](https://github.com/ISYS3462-Squad10HN/customer/pull/322))

### [commerce-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/commerce-service/v0.0.2...commerce-service/v0.0.3) - 2026-12-21

2 pull requests changed this component since [commerce-service/v0.0.2...commerce-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/commerce-service/v0.0.2...commerce-service/v0.0.3).

#### Added
- guard checkout against stale or changed quotes ([#167](https://github.com/ISYS3462-Squad10HN/customer/pull/167))
- connect room selection, checkout and Trips with demo fixtures (#174) ([#226](https://github.com/ISYS3462-Squad10HN/customer/pull/226))

### [commerce-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/compare/commerce-service/v0.0.1...commerce-service/v0.0.2) - 2026-12-20

No pull request changed this component since [commerce-service/v0.0.1...commerce-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/compare/commerce-service/v0.0.1...commerce-service/v0.0.2).

### [commerce-service/v0.0.1](https://github.com/ISYS3462-Squad10HN/customer/commits/commerce-service/v0.0.1) - 2026-12-19

First tagged release of this component. See the [commits up to commerce-service/v0.0.1](https://github.com/ISYS3462-Squad10HN/customer/commits/commerce-service/v0.0.1).

## event-service

### [event-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/event-service/v0.0.3...event-service/v0.0.4) - 2026-12-22

2 pull requests changed this component since [event-service/v0.0.3...event-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/event-service/v0.0.3...event-service/v0.0.4).

#### Added
- expose protected event reads and favourites (#30) ([#317](https://github.com/ISYS3462-Squad10HN/customer/pull/317))

#### Dependencies
- use patched Tomcat for servlet services (#321) ([#322](https://github.com/ISYS3462-Squad10HN/customer/pull/322))

### [event-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/event-service/v0.0.2...event-service/v0.0.3) - 2026-12-21

2 pull requests changed this component since [event-service/v0.0.2...event-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/event-service/v0.0.2...event-service/v0.0.3).

#### Added
- map Kafka suggestions and validate correlated replies (#109) ([#311](https://github.com/ISYS3462-Squad10HN/customer/pull/311))
- persist favourite alert schedules (#114) ([#312](https://github.com/ISYS3462-Squad10HN/customer/pull/312))

### [event-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/commits/event-service/v0.0.2) - 2026-12-20

First tagged release of this component. See the [commits up to event-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/commits/event-service/v0.0.2).

## notification-service

### [notification-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/notification-service/v0.0.3...notification-service/v0.0.4) - 2026-12-22

1 pull request changed this component since [notification-service/v0.0.3...notification-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/notification-service/v0.0.3...notification-service/v0.0.4).

#### Dependencies
- use patched Tomcat for servlet services (#321) ([#322](https://github.com/ISYS3462-Squad10HN/customer/pull/322))

### [notification-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/notification-service/v0.0.2...notification-service/v0.0.3) - 2026-12-21

1 pull request changed this component since [notification-service/v0.0.2...notification-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/notification-service/v0.0.2...notification-service/v0.0.3).

#### Added
- deliver email intents and live Inbox updates (#281) ([#282](https://github.com/ISYS3462-Squad10HN/customer/pull/282))

### [notification-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/compare/notification-service/v0.0.1...notification-service/v0.0.2) - 2026-12-20

No pull request changed this component since [notification-service/v0.0.1...notification-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/compare/notification-service/v0.0.1...notification-service/v0.0.2).

### [notification-service/v0.0.1](https://github.com/ISYS3462-Squad10HN/customer/commits/notification-service/v0.0.1) - 2026-12-19

First tagged release of this component. See the [commits up to notification-service/v0.0.1](https://github.com/ISYS3462-Squad10HN/customer/commits/notification-service/v0.0.1).

## review-service

### [review-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/review-service/v0.0.3...review-service/v0.0.4) - 2026-12-22

1 pull request changed this component since [review-service/v0.0.3...review-service/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/review-service/v0.0.3...review-service/v0.0.4).

#### Dependencies
- use patched Tomcat for servlet services (#321) ([#322](https://github.com/ISYS3462-Squad10HN/customer/pull/322))

### [review-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/review-service/v0.0.2...review-service/v0.0.3) - 2026-12-21

1 pull request changed this component since [review-service/v0.0.2...review-service/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/review-service/v0.0.2...review-service/v0.0.3).

#### Added
- serve the public feedback options catalogue (#100) ([#270](https://github.com/ISYS3462-Squad10HN/customer/pull/270))

### [review-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/commits/review-service/v0.0.2) - 2026-12-20

First tagged release of this component. See the [commits up to review-service/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/commits/review-service/v0.0.2).

## api-gateway

### [api-gateway/v0.2.0](https://github.com/ISYS3462-Squad10HN/customer/compare/api-gateway/v0.1.0...api-gateway/v0.2.0) - 2027-01-01

2 pull requests changed this component since [api-gateway/v0.1.0...api-gateway/v0.2.0](https://github.com/ISYS3462-Squad10HN/customer/compare/api-gateway/v0.1.0...api-gateway/v0.2.0).

#### Added
- limit signed-in customers and visitors on every route (#84) ([#527](https://github.com/ISYS3462-Squad10HN/customer/pull/527))
- wire private Event suggestion delivery (#538) ([#540](https://github.com/ISYS3462-Squad10HN/customer/pull/540))

### [api-gateway/v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/compare/api-gateway/v0.0.3...api-gateway/v0.1.0) - 2027-01-01

21 pull requests changed this component since [api-gateway/v0.0.3...api-gateway/v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/compare/api-gateway/v0.0.3...api-gateway/v0.1.0).

#### Added
- route public search through the opt-in Provider adapter (#113) ([#308](https://github.com/ISYS3462-Squad10HN/customer/pull/308))
- generate release notes and record the published image (#319) ([#320](https://github.com/ISYS3462-Squad10HN/customer/pull/320))
- bring the reviewed booking and payment stack into main (#96) ([#331](https://github.com/ISYS3462-Squad10HN/customer/pull/331))
- run payments and Premium without the demo (#90) ([#385](https://github.com/ISYS3462-Squad10HN/customer/pull/385))
- route Identity operations with a request limit (#19) ([#395](https://github.com/ISYS3462-Squad10HN/customer/pull/395))
- run a standalone Kafka provider through signed main deployments (#367, #377) ([#409](https://github.com/ISYS3462-Squad10HN/customer/pull/409))
- route protected Event and Inbox operations (#105, #281) ([#454](https://github.com/ISYS3462-Squad10HN/customer/pull/454))
- let customers upload a profile picture (#102) ([#487](https://github.com/ISYS3462-Squad10HN/customer/pull/487))
- enable authenticated PMS fixture journeys (#535) ([#536](https://github.com/ISYS3462-Squad10HN/customer/pull/536))
- authenticate private engagement handoffs (#535) ([#537](https://github.com/ISYS3462-Squad10HN/customer/pull/537))

#### Dependencies
- use patched Tomcat for servlet services (#321) ([#322](https://github.com/ISYS3462-Squad10HN/customer/pull/322))
- pin Kafka Snappy JNI to 1.1.10.12 (#207) ([#345](https://github.com/ISYS3462-Squad10HN/customer/pull/345))
- bump the maven-non-major group with 4 updates ([#354](https://github.com/ISYS3462-Squad10HN/customer/pull/354))
- bump at.yawk.lz4:lz4-java from 1.16.0 to 1.17.0 in the maven-non-major group ([#471](https://github.com/ISYS3462-Squad10HN/customer/pull/471))
- bump org.xerial.snappy:snappy-java from 1.1.10.12 to 1.1.10.13 ([#473](https://github.com/ISYS3462-Squad10HN/customer/pull/473))

#### Fixed
- patch shared compression and Registry dependency vulnerabilities (#205) ([#338](https://github.com/ISYS3462-Squad10HN/customer/pull/338))
- recheck verified session expiry before forwarding (#105, #281) ([#494](https://github.com/ISYS3462-Squad10HN/customer/pull/494))
- prepare backward-compatible registry client images (#388) ([#501](https://github.com/ISYS3462-Squad10HN/customer/pull/501))

Internal changes (build, chore, CI, docs, refactor, style, test): #348, #349, #358.

### [api-gateway/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/api-gateway/v0.0.2...api-gateway/v0.0.3) - 2026-12-21

3 pull requests changed this component since [api-gateway/v0.0.2...api-gateway/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/api-gateway/v0.0.2...api-gateway/v0.0.3).

#### Added
- connect room selection, checkout and Trips with demo fixtures (#174) ([#226](https://github.com/ISYS3462-Squad10HN/customer/pull/226))
- serve the public feedback options catalogue (#100) ([#270](https://github.com/ISYS3462-Squad10HN/customer/pull/270))

#### Fixed
- route anonymous provider searches with bounded deadlines (#113) ([#310](https://github.com/ISYS3462-Squad10HN/customer/pull/310))

### [api-gateway/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/commits/api-gateway/v0.0.2) - 2026-12-20

First tagged release of this component. See the [commits up to api-gateway/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/commits/api-gateway/v0.0.2).

## service-registry

### [service-registry/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/service-registry/v0.0.3...service-registry/v0.0.4) - 2026-12-22

1 pull request changed this component since [service-registry/v0.0.3...service-registry/v0.0.4](https://github.com/ISYS3462-Squad10HN/customer/compare/service-registry/v0.0.3...service-registry/v0.0.4).

#### Dependencies
- use patched Tomcat for servlet services (#321) ([#322](https://github.com/ISYS3462-Squad10HN/customer/pull/322))

### [service-registry/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/service-registry/v0.0.2...service-registry/v0.0.3) - 2026-12-21

No pull request changed this component since [service-registry/v0.0.2...service-registry/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/service-registry/v0.0.2...service-registry/v0.0.3).

### [service-registry/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/compare/service-registry/v0.0.1...service-registry/v0.0.2) - 2026-12-20

No pull request changed this component since [service-registry/v0.0.1...service-registry/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/compare/service-registry/v0.0.1...service-registry/v0.0.2).

### [service-registry/v0.0.1](https://github.com/ISYS3462-Squad10HN/customer/commits/service-registry/v0.0.1) - 2026-12-19

First tagged release of this component. See the [commits up to service-registry/v0.0.1](https://github.com/ISYS3462-Squad10HN/customer/commits/service-registry/v0.0.1).

## web

### [web/v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/compare/web/v0.0.3...web/v0.1.0) - 2027-01-01

48 pull requests changed this component since [web/v0.0.3...web/v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/compare/web/v0.0.3...web/v0.1.0).

#### Added
- add the forgot and reset password pages (#19) ([#280](https://github.com/ISYS3462-Squad10HN/customer/pull/280))
- recover checkout across reloads and explain unavailable order states (#174) ([#284](https://github.com/ISYS3462-Squad10HN/customer/pull/284))
- distinguish disconnected listings from search outages (#307) ([#314](https://github.com/ISYS3462-Squad10HN/customer/pull/314))
- pour a liquid panel between sign-in and registration (#19) ([#323](https://github.com/ISYS3462-Squad10HN/customer/pull/323))
- continue with Google and finish SSO sign-up (#20) ([#326](https://github.com/ISYS3462-Squad10HN/customer/pull/326))
- bring the reviewed booking and payment stack into main (#96) ([#331](https://github.com/ISYS3462-Squad10HN/customer/pull/331))
- connect gated room and catalogue readers (#89) ([#364](https://github.com/ISYS3462-Squad10HN/customer/pull/364))
- show the web build and add a public release history page (#380) ([#383](https://github.com/ISYS3462-Squad10HN/customer/pull/383))
- book partner stays priced and paid by the hotel (#76) ([#384](https://github.com/ISYS3462-Squad10HN/customer/pull/384))
- route Identity operations with a request limit (#19) ([#395](https://github.com/ISYS3462-Squad10HN/customer/pull/395))
- open the sign-in form directly and show flags in phone sign-in (#19) ([#396](https://github.com/ISYS3462-Squad10HN/customer/pull/396))
- add local Provider public review feed (#268) ([#399](https://github.com/ISYS3462-Squad10HN/customer/pull/399))
- separate the escrow steps in Stripe test mode ([#446](https://github.com/ISYS3462-Squad10HN/customer/pull/446))
- tell a Google visitor that the email already has an account (#20) ([#469](https://github.com/ISYS3462-Squad10HN/customer/pull/469))
- let customers read and edit their profile (#102) ([#479](https://github.com/ISYS3462-Squad10HN/customer/pull/479))
- let customers upload a profile picture (#102) ([#487](https://github.com/ISYS3462-Squad10HN/customer/pull/487))
- expand Testing market fixtures (#497) ([#500](https://github.com/ISYS3462-Squad10HN/customer/pull/500))
- reuse Stripe test-card checkout for normal Premium (#90) ([#529](https://github.com/ISYS3462-Squad10HN/customer/pull/529))
- isolate Production Stripe sandbox checkout ([#533](https://github.com/ISYS3462-Squad10HN/customer/pull/533))

#### Dependencies
- bump typescript from 7.0.2 to 7.1.2 in /apps/web in the npm-non-major group ([#353](https://github.com/ISYS3462-Squad10HN/customer/pull/353))
- bump the npm-non-major group in /apps/web with 3 updates ([#472](https://github.com/ISYS3462-Squad10HN/customer/pull/472))

#### Fixed
- harden results and preserve room selection (#89, #91) ([#243](https://github.com/ISYS3462-Squad10HN/customer/pull/243))
- keep verified bookings visible on partial pages (#99) ([#327](https://github.com/ISYS3462-Squad10HN/customer/pull/327))
- clarify provider reference after failed payment (#99) ([#373](https://github.com/ISYS3462-Squad10HN/customer/pull/373))
- clarify the first web release and verify the served build (#380) ([#402](https://github.com/ISYS3462-Squad10HN/customer/pull/402))
- keep the original destination when switching account forms (#428) ([#430](https://github.com/ISYS3462-Squad10HN/customer/pull/430))
- refresh Premium on return and rehearse Seoul Inbox recovery (#118) ([#436](https://github.com/ISYS3462-Squad10HN/customer/pull/436))
- preserve Google registration returns and Premium recovery focus ([#439](https://github.com/ISYS3462-Squad10HN/customer/pull/439))
- retain Premium recovery focus across window switches ([#440](https://github.com/ISYS3462-Squad10HN/customer/pull/440))
- reconnect the Inbox promptly after quiet stream rotations (#281) ([#442](https://github.com/ISYS3462-Squad10HN/customer/pull/442))
- hand off the selected branch on gated room details (#89) ([#478](https://github.com/ISYS3462-Squad10HN/customer/pull/478))
- fit calendar touch targets and describe registered markets (#91) ([#480](https://github.com/ISYS3462-Squad10HN/customer/pull/480))
- show the eligible Premium room offer on detail (#89) ([#481](https://github.com/ISYS3462-Squad10HN/customer/pull/481))
- return to the original page after an activation or reset email (#18, #19) ([#482](https://github.com/ISYS3462-Squad10HN/customer/pull/482))
- open the right booking and recover event actions safely (#281, #105, #25) ([#483](https://github.com/ISYS3462-Squad10HN/customer/pull/483))
- align provider result actions (#91) ([#484](https://github.com/ISYS3462-Squad10HN/customer/pull/484))
- render room covers from approved media origins (#89) ([#485](https://github.com/ISYS3462-Squad10HN/customer/pull/485))
- recover signed checkout after payment interruption (#174, #96) ([#486](https://github.com/ISYS3462-Squad10HN/customer/pull/486))
- group Account actions by purpose (#173) ([#490](https://github.com/ISYS3462-Squad10HN/customer/pull/490))
- focus contextual admin event headings (#25) ([#491](https://github.com/ISYS3462-Squad10HN/customer/pull/491))
- polish responsive portal header (#233) ([#492](https://github.com/ISYS3462-Squad10HN/customer/pull/492))
- give the links around the account forms a 44px target (#19) ([#502](https://github.com/ISYS3462-Squad10HN/customer/pull/502))
- refine guest navigation, destination browsing and account forms (#519) ([#520](https://github.com/ISYS3462-Squad10HN/customer/pull/520))
- quote new demo room bookings in USD (#521) ([#522](https://github.com/ISYS3462-Squad10HN/customer/pull/522))
- validate USD provider price cent precision (#497) ([#531](https://github.com/ISYS3462-Squad10HN/customer/pull/531))

Internal changes (build, chore, CI, docs, refactor, style, test): #348, #349, #358.

### [web/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/web/v0.0.2...web/v0.0.3) - 2026-12-21

7 pull requests changed this component since [web/v0.0.2...web/v0.0.3](https://github.com/ISYS3462-Squad10HN/customer/compare/web/v0.0.2...web/v0.0.3).

#### Added
- connect room selection, checkout and Trips with demo fixtures (#174) ([#226](https://github.com/ISYS3462-Squad10HN/customer/pull/226))
- choose the phone country code from a list with flags (#18) ([#264](https://github.com/ISYS3462-Squad10HN/customer/pull/264))
- request another activation link from an expired one (#18) ([#278](https://github.com/ISYS3462-Squad10HN/customer/pull/278))
- deliver email intents and live Inbox updates (#281) ([#282](https://github.com/ISYS3462-Squad10HN/customer/pull/282))
- add gated full-text search and preserve ranked pages (#104) ([#297](https://github.com/ISYS3462-Squad10HN/customer/pull/297))

#### Fixed
- validate dispatch state and refine the order view (#99) ([#271](https://github.com/ISYS3462-Squad10HN/customer/pull/271))
- route anonymous provider searches with bounded deadlines (#113) ([#310](https://github.com/ISYS3462-Squad10HN/customer/pull/310))

### [web/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/compare/web/v0.0.1...web/v0.0.2) - 2026-12-20

3 pull requests changed this component since [web/v0.0.1...web/v0.0.2](https://github.com/ISYS3462-Squad10HN/customer/compare/web/v0.0.1...web/v0.0.2).

#### Added
- restore, refresh and end the customer session (#82) ([#261](https://github.com/ISYS3462-Squad10HN/customer/pull/261))
- connect Premium checkout, regional events and Inbox ([#276](https://github.com/ISYS3462-Squad10HN/customer/pull/276))

#### Fixed
- verify Premium membership and preserve protected return URLs ([#265](https://github.com/ISYS3462-Squad10HN/customer/pull/265))

### [web/v0.0.1](https://github.com/ISYS3462-Squad10HN/customer/commits/web/v0.0.1) - 2026-12-19

First tagged release of this component. See the [commits up to web/v0.0.1](https://github.com/ISYS3462-Squad10HN/customer/commits/web/v0.0.1).
