# Web features

## Inputs

- [Web workspace](../../CONTEXT.md) and the [architecture and contract references](../../../../architecture/CONTEXT.md).

## Process

Create a feature folder when the first real route or interaction is implemented. Keep its views, state hooks, HTTP DTO adapters and tests together. Cross the service boundary through the public API.

## Outputs

An owned feature integrated into the web application. Reusable interaction behaviour belongs in [shared](../shared/CONTEXT.md).

## Check

Exercise this feature in isolation and through its normal browser entry point.
