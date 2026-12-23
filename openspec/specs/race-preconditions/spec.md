# race-preconditions Specification

## Purpose

Checks made before the first trial, so that a run whose setup prevents a race is stopped instead of reported as a pass.

## Requirements

### Requirement: Opt-in pool capacity check
When requested, the library SHALL confirm once, before the first trial, that the data source can provide one separate PostgreSQL session per worker at the same time. If it cannot, the run SHALL abort before any reset or operation.

#### Scenario: Pool smaller than the worker count
- **GIVEN** a pool of 1 connection and 20 workers
- **WHEN** a run with the check starts
- **THEN** the run aborts and reports that it got 1 of 20 connections

#### Scenario: Connections opened only on first use
- **GIVEN** a data source that hands out connections freely but opens a session only on first use, over a pool of 1
- **WHEN** a run with the check and 2 workers starts
- **THEN** the run aborts

#### Scenario: One shared session
- **GIVEN** a data source that returns the same session every time
- **WHEN** a run with the check starts
- **THEN** the run aborts

### Requirement: Pool check returns what it borrowed
The pool check SHALL return every connection it borrowed, including after a failure, timeout or interruption, and SHALL NOT borrow more after it has been abandoned. If a connection cannot be returned while the check is running, the run SHALL abort.

#### Scenario: Interrupted while a borrow is blocked
- **GIVEN** one connection is held and the next borrow is blocked
- **WHEN** the caller is interrupted
- **THEN** the held connection is returned without waiting for the blocked borrow
- **AND** a connection that arrives later is closed without being used

### Requirement: Pool check is bounded
The pool check SHALL have the same time limit as a trial. After it is abandoned, the caller SHALL wait at most one more second for held connections to be returned.

#### Scenario: Returning a connection blocks
- **GIVEN** the check was abandoned and returning a held connection blocks
- **WHEN** one second has passed
- **THEN** the run aborts and notes that connections are still being returned

### Requirement: Impossible expectations are rejected
The library SHALL reject expected outcome counts that no error-free trial can meet, before touching the database.

#### Scenario: Counts do not add up
- **WHEN** 2 workers are expected to give 1 success and 0 conflicts, and no rejection type is declared
- **THEN** the run is rejected as wrongly configured

#### Scenario: Rejections without a declared type
- **WHEN** a positive number of rejections is expected and no rejection type is declared
- **THEN** the run is rejected as wrongly configured
