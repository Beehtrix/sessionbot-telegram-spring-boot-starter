# One menu order Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `/help` and the menus list the commands of both kinds by their bean's place in Spring's order, then in
declaration order (#167).

**Architecture:** `HandlerMethods`, which already walks every bean in registration order, notes each command bean's
order (Spring's `AnnotationAwareOrderComparator` with a factory-method source, as for an injected `List`) and
command names. It sorts them stably and passes the names to `CommandsFactory.orderCommands`, which sorts the list
`HelpCommand` shares in place.

**Tech Stack:** Java 25, Spring Boot 4.1 (Spring Framework 7.1), JUnit 5, AssertJ, Maven.

**Spec:** `docs/superpowers/specs/2026-12-18-menu-order-design.md`

## Global Constraints

- The build fails on any compiler warning (`showDeprecation` + `failOnWarning`). Code and tests that use
  `@BotCommand` or `@CommandMethod` carry `@SuppressWarnings("removal")`.
- An app with one kind of command and no order on its command beans keeps its order. Every existing test passes
  unchanged, apart from `theMenuOrderIsBeanThenDeclarationOrder`, which Task 1 rewrites for the new rule.
- No `@Order` on `@OnCommand` methods.
- Code style from CLAUDE.md:
  - no one-letter identifiers;
  - class members ordered public first, private records last;
  - javadoc of a sentence or two.
- Commits:
  - no AI attribution;
  - never stage `target/`, `.idea/` or `.DS_Store`.
- Tests: `mvn -q test -Dtest=<Classes>` per step, and the whole suite `mvn test` at the end of each task. Read
  warnings without `-q`: `grep '^\[WARNING\] .*\.java:\['`.

## Review Focus

1. **A CGLIB-proxied bean with `@Order` on its class** keeps that order. The instance's class is the proxy, so the
   order must come from the target type or the type hierarchy. Pinned in Task 1 (`aProxiedOrderedBeanKeepsItsPlace`).
2. **A singleton registered without a bean definition** (`registerSingleton`) is listed and does not fail on
   `NoSuchBeanDefinitionException`. Pinned in Task 1 (`aSingletonWithoutADefinitionIsListed`).
3. **A `@BotCommand` class with `@OnCommand` methods** lists its own command first, at its bean's place. Pinned in
   Task 1 (`aBotCommandClassListsItsOwnCommandFirst`).
4. **`PriorityOrdered` beans** are ordered by their value only: `getOrder` does not put them before every `Ordered`
   bean. For a command bean this is acceptable. The reviewer confirms it reads sensibly.
5. **The offline context** (`CommandChecks`) runs the same `HandlerMethods`. It must not fail where the online one
   passes, for example on a definition lookup. The existing offline tests cover the startup; no test can see the
   order offline.

---

### Task 1: One order for both kinds

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/CommandsFactory.java` (new `orderCommands`; the
  `registerCommands` javadoc)
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/HandlerMethods.java` (`afterSingletonsInstantiated`,
  new private `order`, private record `CommandBean`)
- Test: `src/test/java/io/github/baevkir/sessionbot/internal/CommandsFactoryTest.java`
- Test: `src/test/java/io/github/baevkir/sessionbot/autoconfigure/OnCommandHandlersTest.java`

**Interfaces:**
- Produces: `public void orderCommands(List<String> names)` on `CommandsFactory`. It sorts `botCommands` (the list
  `HelpCommand` was built with) stably, by the position of `getCommandIdentifier()` in `names`. A command not in
  `names` goes after the named ones and keeps its relative order.

- [ ] **Step 1: Write the failing `CommandsFactoryTest` test**

```java
@Test
void ordersTheCommandsHelpListsAndLeavesTheUnnamedLast() {
    var help = new HelpCommand(List.of(command("a"), command("b"), command("c")), Fixtures.labels(Locale.ENGLISH));
    var factory = new CommandsFactory(help, help.getBotCommands());
    factory.start();

    factory.orderCommands(List.of("c", "a"));

    assertThat(factory.getCommands()).extracting(RegisteredCommand::getCommandIdentifier)
        .containsExactly("help", "c", "a", "b");
    assertThat(help.getBotCommands()).extracting(RegisteredCommand::getCommandIdentifier)
        .containsExactly("c", "a", "b");
}
```

- [ ] **Step 2: Run it to see it fail**

Run: `mvn -q test -Dtest=CommandsFactoryTest`
Expected: compilation error, `cannot find symbol … orderCommands`.

- [ ] **Step 3: Implement `orderCommands(List<String> names)` in `CommandsFactory`**

Use `botCommands.sort` with a comparator on the name's index; an index of -1 maps to `Integer.MAX_VALUE`.
`List.sort` is stable. Javadoc: "Puts the commands in this order of names, the one `/help` and the menus list; a
command it does not name goes after them." In the `registerCommands` javadoc, drop "after the `@BotCommand`s" and
"in this order". Its comment about the list `HelpCommand` was built with stays.

- [ ] **Step 4: Run it to see it pass**

Run: `mvn -q test -Dtest=CommandsFactoryTest`
Expected: all tests pass.

- [ ] **Step 5: Write the failing `OnCommandHandlersTest` tests**

The test beans are public static nested classes beside the existing ones. Each `@OnCommand` has a description and
returns `reply(name)`.
- `OrderedCommands`: `@Order(1)`, with `@OnCommand("first")`.
- `OrderedBotCommand`: `@Order(2) @BotCommand(value = "second", description = "Second")`, with one `@CommandMethod`.
- `OrderedInstance`: implements `Ordered` (`getOrder()` returns 0), with `@OnCommand("early")`.
- `OrderedBeanConfiguration`: a `@Configuration(proxyBeanMethods = false)` with `@Bean @Order(1) SecondBean
  orderedSecondBean()`.

The tests:
- Rewrite `theMenuOrderIsBeanThenDeclarationOrder` as `bothKindsFollowTheBeanOrder`:
  - beans `DeclaredOrder`, then `OrderBotCommand`, then `SecondBean`;
  - expect `help, zeta, alpha, mid, order, beta`.
- `helpAndTheDefaultMenuFollowTheOrder`:
  - the same three beans;
  - the `/help` text `containsSubsequence("/zeta", "/alpha", "/mid", "/order", "/beta")`;
  - the captured `SetMyCommands`' commands are exactly `help, zeta, alpha, mid, order, beta` (as
    `theDefaultMenuListsCommandMethods` captures it).
- `anOrderOnTheClassComesFirst`:
  - beans `DeclaredOrder`, `OrderedBotCommand`, `OrderedCommands`;
  - expect `help, first, second, zeta, alpha, mid`.
- `anOrderedInstanceTakesItsPlace`:
  - beans `DeclaredOrder`, `OrderedInstance`;
  - expect `help, early, zeta, alpha, mid`.
- `anOrderOnTheBeanMethodPlacesItsBean`:
  - `.withBean(DeclaredOrder.class).withUserConfiguration(OrderedBeanConfiguration.class)`;
  - expect `help, beta, zeta, alpha, mid`.
- `aBotCommandClassListsItsOwnCommandFirst`:
  - beans `DeclaredOrder`, `CommandWithMethod`;
  - expect `help, zeta, alpha, mid, kit, extra`.
- `aProxiedOrderedBeanKeepsItsPlace`:
  - `DeclaredOrder`, then `withBean("orderedCommands", OrderedCommands.class, () -> (OrderedCommands) proxied(new
    OrderedCommands(), new AtomicInteger()))`;
  - expect `help, first, zeta, alpha, mid`.
- `aSingletonWithoutADefinitionIsListed`:
  - `.withInitializer(context -> context.getBeanFactory().registerSingleton("manualSecond", new SecondBean()))` and
    `DeclaredOrder`;
  - the context has not failed, and the identifiers are `help, zeta, alpha, mid, beta`. Manual singletons come after
    the definitions.
- `botCommandsAloneKeepTheirOrder`:
  - beans `OrderBotCommand`, then `LegacyCommand`;
  - expect `help, order, legacy`.

- [ ] **Step 6: Run them to see which fail**

Run: `mvn -q test -Dtest=OnCommandHandlersTest`

Expected:
- These six fail on the order: `bothKindsFollowTheBeanOrder`, `helpAndTheDefaultMenuFollowTheOrder`,
  `anOrderOnTheClassComesFirst`, `anOrderedInstanceTakesItsPlace`, `anOrderOnTheBeanMethodPlacesItsBean` and
  `aBotCommandClassListsItsOwnCommandFirst`.
- `aProxiedOrderedBeanKeepsItsPlace` fails too: `first` comes last.
- These two pass already, as guards of the new path: `aSingletonWithoutADefinitionIsListed` and
  `botCommandsAloneKeepTheirOrder`.

- [ ] **Step 7: Implement the order in `HandlerMethods`**

- `private record CommandBean(int order, List<String> commandNames)`, last in the class.
- `private static int order(ConfigurableListableBeanFactory beanFactory, String beanName, Object bean)`:
  - returns `AnnotationAwareOrderComparator.INSTANCE.getOrder(bean, instance -> orderSources(...))`;
  - the sources, only when `beanFactory.containsBeanDefinition(beanName)` and the merged definition is a
    `RootBeanDefinition`: its `getResolvedFactoryMethod()` if not null, then its `getTargetType()` if not null and
    not `bean.getClass()`. The result is an `Object[]`, or `null` when there is no definition.
  - Javadoc: "The bean's place in Spring's order, as for an injected `List`: the `@Bean` method's `@Order` first."
- In `afterSingletonsInstantiated`:
  - read `botCommandName(userType)` before the candidate and empty-methods checks, so a `@BotCommand`-only bean is
    noted too;
  - for every bean with a `@BotCommand` name or `@OnCommand` methods, add `new CommandBean(order(...), names)`, where
    `names` is the `@BotCommand` name, if any, then `commandsByName.keySet()`;
  - after the loop, `commandBeans.sort(Comparator.comparingInt(CommandBean::order))`;
  - call `commandsFactory.registerCommands(commands)`, then `commandsFactory.orderCommands(flattened names)`, then
    `registerActions(actions)` as now.
- Class javadoc: "in bean order" becomes "and orders every command by its bean's place in Spring's order, then by
  declaration".

- [ ] **Step 8: Run them to see them pass**

Run: `mvn -q test -Dtest=OnCommandHandlersTest,CommandsFactoryTest`
Expected: all tests pass.

- [ ] **Step 9: Run the whole suite, warnings included**

Run: `mvn test > target/suite.log 2>&1; tail -30 target/suite.log; grep '^\[WARNING\] .*\.java:\[' target/suite.log`
Expected:
- `BUILD SUCCESS`, `Failures: 0, Errors: 0`;
- no warning lines.

An existing test that fails only because it expected `@OnCommand` commands after a `@BotCommand` is a ruling: update
its expectation and note it in the report.

- [ ] **Step 10: Commit**

```bash
git add src/main/java/io/github/baevkir/sessionbot/internal/CommandsFactory.java \
  src/main/java/io/github/baevkir/sessionbot/internal/HandlerMethods.java \
  src/test/java/io/github/baevkir/sessionbot/internal/CommandsFactoryTest.java \
  src/test/java/io/github/baevkir/sessionbot/autoconfigure/OnCommandHandlersTest.java
git commit -m "feat: one menu order for @BotCommand and @OnCommand, by the bean's place in Spring's order (#167)"
```

### Task 2: Documentation

**Files:**
- Modify: `README.md` ("The menu" paragraph, about lines 194–197; the end of "Migrating from `@BotCommand`", about
  lines 262–263)
- Modify: `CHANGELOG.md` (0.11.0: "Changed" and "Deprecated")
- Modify: `CLAUDE.md` (the last sentence of the `@OnCommand` bullet in "Command dispatch & argument matching")

**Interfaces:**
- Consumes: the rule and the names from Task 1 (`CommandsFactory.orderCommands`, `HandlerMethods`).

- [ ] **Step 1: README, "The menu"**

Replace the first paragraph with:

> The menu lists `/help`, then each bean's commands, the beans in Spring's order: `@Order` or `@Priority` on the
> `@Bean` method or the class, or `Ordered`, first, then the order the context registered them in. A bean's commands
> keep the order its methods are declared in. A `@BotCommand` class (deprecated, see [Migrating from
> `@BotCommand`](#migrating-from-botcommand)) lists its own command first. To place a starter's commands, put
> `@Order` on its bean. The default menu is sent once the context has started, so it lists them; so must a per-chat
> menu (see [Per-chat menus](#per-chat-menus)).

- [ ] **Step 2: README, migrating**

Replace "The templates stay the same, so buttons already in chats keep working. In the menu, the command moves after
the remaining `@BotCommand`s." with "The templates stay the same, so buttons already in chats keep working, and the
command keeps its place in the menu."

- [ ] **Step 3: CHANGELOG**

- Under "Deprecated", make the same replacement as in Step 2: the two sentences become "The templates stay the
  same, so buttons already in chats keep working, and the command keeps its place in the menu." Rewrap the bullet
  at 120 columns.
- Under "Changed", add after the existing entry:

> - `/help` and the menus list the commands of both kinds in one order (#167): the beans in Spring's order
>   (`@Order`, `@Priority` or `Ordered`, then registration), each bean's commands in declaration order. The
>   `@OnCommand` commands were listed after every `@BotCommand`. An app with one kind of command and no order on its
>   command beans keeps its menu. Put `@Order` on a bean to move its commands.

- [ ] **Step 4: CLAUDE.md**

Replace "They are listed after the `@BotCommand`s: beans in registration order, each bean's commands in declaration
order, read from the class file." with:

> `/help` and the menus list the commands of both kinds by their bean's place in Spring's order, as for an injected
> `List` (`@Order` on the `@Bean` method first; equal ones in registration order). Within a bean, its `@BotCommand`
> command comes first, then the bean's `@OnCommand` commands in declaration order, read from the class file.
> `HandlerMethods` works out the order and `CommandsFactory.orderCommands` applies it.

- [ ] **Step 5: Check that no doc still says the old rule**

Run: `grep -n "after the remaining\|listed after the \`@BotCommand\|after the @BotCommand" README.md CHANGELOG.md CLAUDE.md src/main -r`
Expected: only the 0.x CHANGELOG history line about `@OnCommand` (#69), under an older release, which stays.

- [ ] **Step 6: Run the whole suite**

Run: `mvn test > target/suite.log 2>&1; tail -5 target/suite.log`
Expected: `BUILD SUCCESS`.

- [ ] **Step 7: Commit**

```bash
git add README.md CHANGELOG.md CLAUDE.md
git commit -m "docs: one menu order for both kinds of command (#167)"
```
