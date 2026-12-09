# 0003 - "Certified for the category of the model" read as certified for the model

**Status:** Accepted

## Context
T2 must check that both airports are certified for the category of the aircraft model. Since
Assignment 1, airports-routes certifies airports per aircraft model (US106a), and the model is
owned by aircraft-maintenance.

## Decision
T2 checks that both airports hold a certification for the model of the aircraft. A model belongs
to one category, so certifying a model is a finer version of certifying its category.

## Alternatives
- Add a category to the aircraft model (in aircraft-maintenance) and to the airport: a change in
  another service and its events, for the same check.

## Consequences
No change to aircraft-maintenance or to the events. If the group later adds categories, only the
certification check inside `ReserveDepartureSlotUseCase` changes.
