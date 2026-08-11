# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

# Application

## Layout
- base package `domloge.courtbooker`
- source code in `src`
-- java in `src/main/java`
-- unit tests in `src/test/java`

## Build & Run Commands

```bash
mvn clean package          # Build the project
mvn spring-boot:run        # Run the application
mvn test                   # Run all tests
mvn -Dtest=CourtBookerApplicationTests test  # Run a single test class
```

## Writing tests

- Test files are named ```[SOURCE_FILE_NAME]Test.java```
- Test method signatures should be written in the format ```[method being tested]_[test conditions]_[expected outcome]```.

Requires Java 17+ and Maven 3.6+.

## Configuration

The app runs as a CLI (spring.main.web-application-type=none), not a web server. Key properties in `application.properties`:

- `USER_NAME` / `PASSWORD` - Credentials injected via environment variables
- `booking.confirm` - Set to `true` to actually book; defaults to `false` (dry-run mode)
- `booking.venue` - Target venue slug (default: `basingstoke-sports-centre`)
- `booking.activity` - Activity slug (default: `badminton-40min`)

## Architecture

Spring Boot CLI application using the **Strategy pattern** to make court bookings against the better.org.uk API.

**Core flow:** `CourtBookerApplication` (CommandLineRunner) wires a `BookingStrategy` and `BetterApiClient`, optionally logs in, executes the strategy, and prints results.

**Key components:**

- `BookingStrategy` - Interface with `execute(BetterApiClient, boolean confirm)` returning `List<BookingResult>`. New booking behaviors are added by implementing this interface and annotating with `@Component`.
- `TuesdayEveningBookingStrategy` - Concrete strategy targeting Tuesday evening badminton. Slot priority: 19:40 > 20:20 > 19:00. Court preference: courts 2-5 preferred over court 1. Selects up to 2 slots.
- `BetterApiClient` - HTTP client using Java HttpClient. Handles login, availability lookup, slot/court retrieval, and cart operations. API response types are defined as nested Java records within this class.
- `BookingResult` - Record holding time, court name, and optional cart response.

**Adding a new strategy:** Create a new `@Component` class implementing `BookingStrategy`. Only one strategy bean should be active at a time (the current design autowires a single `BookingStrategy`).
