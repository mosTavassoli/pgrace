# pgrace

[![CI](https://github.com/mosTavassoli/pgrace/actions/workflows/ci.yml/badge.svg?branch=master)](https://github.com/mosTavassoli/pgrace/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.mostavassoli/pgrace)](https://central.sonatype.com/artifact/io.github.mostavassoli/pgrace)

**What happens when 10 customers buy your last item at the same moment?**

If all 10 get it, you have a race condition. Normal tests usually miss it. pgrace helps you find it in Java or Kotlin apps that use PostgreSQL:

- **You don't know where to look?** Let your AI agent check your project with the [race-hunter skill](#let-your-ai-look-for-races). It finds suspicious code and uses pgrace to test which bugs are real. It reproduced races in [5 of 5 randomly selected open-source apps](#tried-on-real-projects).
- **You know what to test?** [Write a pgrace test](#use-it-in-your-app). It runs your code many times at once on a real database and checks the saved data.

Just curious? [Run the demo](#see-it-yourself).

## Let your AI look for races

Copy the [race-hunter skill](skills/race-hunter/README.md) into your AI coding agent, open a disposable copy of your project, and ask:

```text
/race-hunter Check this project. Write the report and all test files to ../race-hunter-report.
```

You get a report on up to three suspicions, each with a clear verdict and commands to repeat the test. It never posts anything. In our trials a run took between 36 minutes and almost 3 hours. Read the [safety notes](skills/race-hunter/README.md#safety) first.

## The bug

```java
@Transactional
public void reserve(int itemId) {
    var item = items.findById(itemId).orElseThrow();
    if (item.getStock() <= 0) throw new SoldOutException(itemId);
    item.setStock(item.getStock() - 1);
    reservations.save(new Reservation(itemId));
}
```

With one customer at a time, this is correct. When 10 arrive together, they can all read stock 1, and all of them get the last item.

## The test

```java
@Test
void onlyOneCustomerGetsTheLastItem() {
    PgRace.on(dataSource)
        .race(10, () -> service.reserve(1))   // 10 customers at the same moment
        .rejectsWith(SoldOutException.class)  // "sold out" is a normal answer
        .expectSuccesses(1)                   // only one may win
        .run()
        .assertNoViolations();
}
```

## The result

```text
VIOLATED in 1 of 1 trials. Error trials: 0.

First failing trial: 1
  Successful: 10 (expected 1)
  Rejected: 0
  DB conflicts: 0
  Errors: 0
```

All ten calls succeeded, but only one should have. The number can change from run to run. Fix the code, for example with a lock or an atomic update, and the test passes.

## See it yourself

You need Java 21, Maven and Docker. The first run takes longer because it downloads everything.

```sh
git clone https://github.com/mosTavassoli/pgrace.git
cd pgrace
mvn -pl pgrace-spring-example -am "-Dtest=ReservationRaceTest#demoNaiveReservationRace" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dpgrace.demo=true" test
```

Look for `VIOLATED` in the output. Maven still ends with `BUILD SUCCESS`, because this demo only prints the report. In rare cases it can finish without seeing the race.

## Use it in your app

**1. Add pgrace.** It needs Java 17 or newer and has no runtime dependencies.

```xml
<dependency>
    <groupId>io.github.mostavassoli</groupId>
    <artifactId>pgrace</artifactId>
    <version>0.3.0</version>
    <scope>test</scope>
</dependency>
```

Gradle: `testImplementation("io.github.mostavassoli:pgrace:0.3.0")`

**2. Copy this test** and change the reset SQL, the service call, the exception and the expected number. It is for a Spring Boot 4 or 3 app that already uses PostgreSQL. On Spring Boot 3, use the import named in the comment. Add the [Spring test dependencies](docs/guide.md#test-dependencies) for your version and start Docker.

```java
import io.github.mostavassoli.pgrace.PgRace;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer; // Spring Boot 3: org.testcontainers.containers.PostgreSQLContainer

@SpringBootTest
@Testcontainers
class LastItemRaceTest { // do not put @Transactional here
    @Container @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired DataSource dataSource;
    @Autowired ReservationService service;

    @Test
    void onlyOneCustomerGetsTheLastItem() {
        PgRace.on(dataSource)
            .reset("UPDATE item SET stock = 1 WHERE id = 1; DELETE FROM reservation") // before every trial
            .race(10, () -> service.reserve(1))
            .rejectsWith(SoldOutException.class)
            .expectSuccesses(1)
            .checkPoolCapacity() // stop if there are too few connections for a real race
            .trials(20) // try 20 times, because a race does not show up every time
            .run()
            .assertNoViolations();
    }
}
```

- The tables and item 1 must already exist, for example from your migrations.
- Each service call must finish its own transaction. A call that returns normally counts as a success, even if it returns `false`.
- Only use a database you can throw away: `reset` changes real rows.

**3. Run it.** If pgrace sees a likely setup mistake, it ends with a hint. See also [common problems](docs/guide.md#common-problems).

A pass means that no violation was seen, not that none can happen. [What pgrace can miss](docs/guide.md#what-pgrace-can-miss).

**Two different actions?** Race them against each other:

```java
.race(() -> orders.pay(1), () -> orders.cancel(1))
.spreadStarts(Duration.ofMillis(100)) // also start them up to 100 ms apart
.trials(200)
```

[When to use this, and how to choose the delay](docs/guide.md#two-different-actions).

## Why not write it yourself?

For one simple test, you can. A thread pool and a `CountDownLatch` are enough. pgrace helps when you want more:

- **Many tries:** it resets the data, runs the race again and tells you how often it failed.
- **The saved data:** it checks your rules in the database after every try, not only what the calls returned.
- **Clear results:** "sold out", a database conflict and a real error are counted separately.
- **Fewer false passes:** it can check for a connection pool that is too small, and try different start times.

## Tried on real projects

We randomly selected 5 of 19 open-source applications and gave an AI the race-hunter skill. In all 5, a second AI session reproduced at least one race.

- **13 findings** were worth keeping. Two more turned out to be limits that the project already accepts.
- **One maintainer** has accepted a finding, committed a fix and published a security advisory. The fix is not in a release yet. The other findings are not confirmed.
- These are local tests. They do not show how often the bugs happen in real use. For one project, we changed who does the second check after seeing its first result; without it, the result is 4 of 4.

[All results, limits and measurements](docs/results.md)

## Tell me how it went

I'm looking for 3 people to try pgrace on their own code. "It found nothing" and "I got stuck" help too: [join the discussion](https://github.com/mosTavassoli/pgrace/discussions/1).

## More

- [Guide](docs/guide.md): stricter checks, SQL rules, plain JDBC and how a trial runs
- [Results](docs/results.md): real projects, measurements and case studies
- [Changelog](CHANGELOG.md) and [change history](openspec/README.md)
