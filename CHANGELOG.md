# Changelog

All notable changes to each Customer Portal component are listed here. Each component has its own section, newest tag first, and each list starts at that component's first tag. A pull request that changed several components appears under each of them. The group names follow the release pages and the layout follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Tags have the form `component/vX.Y.Z`. Regenerate this file with `node scripts/release/refresh-changelog.mjs --write` after publishing a release. Verify without writing using `node scripts/release/refresh-changelog.mjs --check`.

## identity-service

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
