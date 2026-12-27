package fr.folio.web;

import static fr.folio.web.SessionController.given;

import fr.folio.store.Accounts.Account;
import fr.folio.store.Banking;
import fr.folio.store.Books;
import fr.folio.store.Entries;
import fr.folio.store.Ledger;
import fr.folio.store.Role;
import fr.folio.store.Years;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Patch;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Put;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Controller("/api/books")
@ExecuteOn(TaskExecutors.BLOCKING)
class BookController {
  record BookBody(String name, String siren, LocalDate starts, LocalDate ends) {}

  record AccountBody(String number, String name) {}

  record MemberBody(String email, Role role) {}

  record Ids(List<Long> ids) {}

  record Groups(List<List<Long>> groups) {}

  record DayBody(LocalDate day) {}

  private final Books books;
  private final Entries entries;
  private final Years years;
  private final Ledger ledger;
  private final Banking banking;

  BookController(Books books, Entries entries, Years years, Ledger ledger, Banking banking) {
    this.books = books;
    this.entries = entries;
    this.years = years;
    this.ledger = ledger;
    this.banking = banking;
  }

  @Get
  List<Books.Summary> list(Account me) {
    return books.list(me.id());
  }

  @Post
  Map<String, Long> create(Account me, @Body BookBody body) {
    return Map.of("id", books.create(me.id(), given(body.name), body.siren, given(body.starts), given(body.ends)));
  }

  @Get("/{book}")
  Books.Detail get(Account me, long book) {
    return books.get(book, me.id());
  }

  @Patch("/{book}")
  void edit(Account me, long book, @Body BookBody body) {
    books.edit(book, me.id(), given(body.name), body.siren);
  }

  @Delete("/{book}")
  void delete(Account me, long book) {
    books.delete(book, me.id());
  }

  @Post("/{book}/accounts")
  void addAccount(Account me, long book, @Body AccountBody body) {
    books.addAccount(book, me.id(), given(body.number), given(body.name));
  }

  @Patch("/{book}/accounts/{number}")
  void renameAccount(Account me, long book, String number, @Body AccountBody body) {
    books.renameAccount(book, me.id(), number, given(body.name));
  }

  @Get("/{book}/members")
  List<Books.Member> members(Account me, long book) {
    return books.members(book, me.id());
  }

  @Put("/{book}/members")
  void setMember(Account me, long book, @Body MemberBody body) {
    books.setMember(book, me.id(), given(body.email), body.role);
  }

  @Delete("/{book}/members/{member}")
  void removeMember(Account me, long book, long member) {
    books.removeMember(book, me.id(), member);
  }

  // Écritures

  @Post("/{book}/entries")
  Entries.Entry addEntry(Account me, long book, @Body Entries.Draft body) {
    return entries.create(book, me.id(), body);
  }

  @Get("/{book}/entries/{id}")
  Entries.Entry entry(Account me, long book, long id) {
    return entries.get(book, me.id(), id);
  }

  @Put("/{book}/entries/{id}")
  Entries.Entry editEntry(Account me, long book, long id, @Body Entries.Draft body) {
    return entries.update(book, me.id(), id, body);
  }

  @Delete("/{book}/entries/{id}")
  void deleteEntry(Account me, long book, long id) {
    entries.delete(book, me.id(), id);
  }

  @Post("/{book}/entries/{id}/reverse")
  Entries.Entry reverse(Account me, long book, long id, @Body DayBody body) {
    return entries.reverse(book, me.id(), id, given(body.day));
  }

  // Exercices

  @Post("/{book}/years")
  Map<String, Long> addYear(Account me, long book) {
    return Map.of("id", books.addYear(book, me.id()));
  }

  @Get("/{book}/years/{year}/entries")
  Entries.Page entries(Account me, long book, long year, @QueryValue(defaultValue = "") String status, @QueryValue(defaultValue = "") String journal, @QueryValue(defaultValue = "") String q, @QueryValue(defaultValue = "1") int page) {
    return entries.list(book, me.id(), year, new Entries.Filter(status, journal, q), page);
  }

  @Post("/{book}/years/{year}/post")
  Map<String, Integer> post(Account me, long book, long year, @Body Ids body) {
    return Map.of("posted", entries.post(book, me.id(), year, given(body.ids)));
  }

  @Get("/{book}/years/{year}/reports")
  Years.Reports reports(Account me, long book, long year, @QueryValue(defaultValue = "false") boolean drafts) {
    return years.reports(book, me.id(), year, drafts);
  }

  @Get("/{book}/years/{year}/check")
  Years.Check check(Account me, long book, long year) {
    return years.verify(book, me.id(), year);
  }

  @Get("/{book}/years/{year}/fec")
  HttpResponse<byte[]> fec(Account me, long book, long year) {
    var file = years.fec(book, me.id(), year);
    return HttpResponse.ok(file.content()).contentType(MediaType.APPLICATION_OCTET_STREAM_TYPE).header("Content-Disposition", "attachment; filename=\"" + file.fileName() + "\"");
  }

  @Post("/{book}/years/{year}/close")
  void close(Account me, long book, long year) {
    years.close(book, me.id(), year);
  }

  @Get("/{book}/years/{year}/ledger/{number}")
  Ledger.Detail ledger(Account me, long book, long year, String number, @QueryValue(defaultValue = "false") boolean drafts) {
    return ledger.get(book, me.id(), year, number, drafts);
  }

  @Post("/{book}/years/{year}/ledger/{number}/letters")
  void letter(Account me, long book, long year, String number, @Body Groups body) {
    ledger.letter(book, me.id(), year, number, given(body.groups));
  }

  @Delete("/{book}/years/{year}/ledger/{number}/letters/{letter}")
  void unletter(Account me, long book, long year, String number, String letter) {
    ledger.unletter(book, me.id(), year, number, letter);
  }

  // Banque

  @Get("/{book}/bank/{number}")
  Banking.State bank(Account me, long book, String number) {
    return banking.state(book, me.id(), number);
  }

  @Post("/{book}/bank/{number}/statements")
  @Consumes(MediaType.APPLICATION_OCTET_STREAM)
  Banking.Imported load(Account me, long book, String number, @Body byte[] file) {
    return banking.load(book, me.id(), number, file);
  }

  @Post("/{book}/bank/{number}/sure")
  Map<String, Integer> matchSure(Account me, long book, String number) {
    return Map.of("matched", banking.matchSure(book, me.id(), number));
  }

  @Put("/{book}/bank/{number}/lines/{line}/match")
  void match(Account me, long book, String number, long line, @Body Ids body) {
    banking.match(book, me.id(), number, line, given(body.ids));
  }

  @Delete("/{book}/bank/{number}/lines/{line}/match")
  void unmatch(Account me, long book, String number, long line) {
    banking.unmatch(book, me.id(), number, line);
  }

  @Post("/{book}/bank/{number}/lines/{line}/entry")
  Entries.Entry record(Account me, long book, String number, long line, @Body Entries.Draft body) {
    return banking.record(book, me.id(), number, line, body);
  }
}
