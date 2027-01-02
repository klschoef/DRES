# DRES

[![swagger-editor](https://img.shields.io/badge/open--API-in--editor-brightgreen.svg?style=flat&label=client%20open-api-v3)](https://editor.swagger.io/?url=https://raw.githubusercontent.com/dres-dev/DRES/master/doc/oas-client.json)
[![GitHub release](https://img.shields.io/github/release/dres-dev/DRES?include_prereleases=&sort=semver&color=blue)](https://github.com/dres-dev/DRES/releases/)

The Distributed Retrieval Evaluation Server builds uppon the work of https://github.com/klschoef/vbsserver/ to provide the means to evaluate interactive retrieval approaches in various settings, both on-site and distributed.

We provide a dedicated __client__ DRES OpenApi specifications for systems to be evaluated with DRES. Please refer to the [example repo](https://github.com/dres-dev/Client-Examples) for further information and do not forget to [cite](#Citation) our work when using them.

## Requirements

To deploy and run DRES, a JRE of at least Java 17 is required (Java 21 works as well), e.g. [OpenJDK 21](https://jdk.java.net/java-se-ri/21).
Building DRES requires a JDK 17 or 21 (the build uses Gradle 9 and Kotlin 2.4; very new JDKs that Gradle does not support yet, e.g. 27, cannot run the build).
Gradle downloads the Node.js version used for the frontend build on its own.
For development, besides the JDK, addtitionally [NPM](https://www.npmjs.com/) and the [Angular CLI](https://cli.angular.io/) is recommended.

## Citation

We kindly ask you to refer to the following paper in publications mentioning or employing DRES:

> Loris Sauter, Ralph Gasser, Heiko Schuldt, Abraham Bernstein, and Luca Rossetto. 2024. Performance Evaluation in Multimedia Retrieval. ACM Transactions on Multimedia Computing, Communications and Applications. https://doi.org/10.1145/3678881

**Link:** https://dl.acm.org/doi/10.1145/3678881

**Bibtex:**

```
@article{10.1145/3678881,
author = {Sauter, Loris and Gasser, Ralph and Schuldt, Heiko and Bernstein, Abraham and Rossetto, Luca},
title = {Performance Evaluation in Multimedia Retrieval},
year = {2024},
publisher = {Association for Computing Machinery},
address = {New York, NY, USA},
issn = {1551-6857},
url = {https://doi.org/10.1145/3678881},
doi = {10.1145/3678881},
journal = {ACM Transactions on Multimedia Computing, Communications and Applications},
month = oct,
keywords = {Interactive Multimedia Retrieval, Retrieval Evaluation, Interactive Evaluation, Evaluation System}
}
```

We also have a demo publication:

> Rossetto L., Gasser R., Sauter L., Bernstein A., Schuldt H. (2021) A System for Interactive Multimedia Retrieval Evaluations. In: Lokoč J. et al. (eds) MultiMedia Modeling. MMM 2021. Lecture Notes in Computer Science, vol 12573. Springer, Cham.

**Link:** https://doi.org/10.1007/978-3-030-67835-7_33


**Bibtex:**
```
@InProceedings{10.1007/978-3-030-67835-7_33,
author="Rossetto, Luca
and Gasser, Ralph
and Sauter, Loris
and Bernstein, Abraham
and Schuldt, Heiko",
editor="Loko{\v{c}}, Jakub
and Skopal, Tom{\'a}{\v{s}}
and Schoeffmann, Klaus
and Mezaris, Vasileios
and Li, Xirong
and Vrochidis, Stefanos
and Patras, Ioannis",
title="A System for Interactive Multimedia Retrieval Evaluations",
booktitle="MultiMedia Modeling",
year="2021",
publisher="Springer International Publishing",
address="Cham",
pages="385--390",
isbn="978-3-030-67835-7"
}
```

## Setup

DRES consists of two components: The [backend](backend/) and the [frontend](frontend/), each subdirectories of this repository.
The backend is written in Kotlin, hence requires a JVM, and the frontend is written in Angular using Angular-CLI.
However, the entire setup process is Gradle based. To setup DRES, follow these steps:

1. Clone or Download this repository
2. Build the backend using Gradle `$> ./gradlew distZip` (alternatively `$> ./gradlew distTar`). Build on the operating system DRES will run on, since the bundled FFmpeg binaries are downloaded for the build machine's operating system.
3. Extract the generated archive (see `backend/build/distributions`)
4. Run the backend (it serves the frontend) by starting the `backend` script in the `bin` directory

If you want to run DRES from your IDE (e.g. for debuging or development), please remember to run `$> ./gradlew setupFFMpeg` to download the required FFMpeg dependencies!

## Configuration

Both the backend and the frontend have several properties which can be configured using a json configuration file.

### Backend Configuration

The backend looks for a file named `config.json` at the location from where it is started. If this file is not found, default values are used for all configurable settings. To use a different configutation file, pass its path as the first parameter when starting the backend. The configuration file is structured as follows. All values are optional and overwrite the defaults listed below, if set.

```json5

{
  "httpPort":         8080,           //the port to be used for HTTP
  "httpsPort":        8443,           //the port to be used for HTTPS, if enabled
  "enableSsl":        true,           //specifies if HTTPS is supposed to be enabled. If set to true, HTTP connections will be upgraded
  "keystorePath":     "keystore.jks", //path to the Java Key Store file to be used for the SSL certificate
  "keystorePassword": "password",     //password for the Key Store file
  "externalPath":     "./external",   //path for external media items
  "dataPath":         "./data",       //path where the local database is to be stored
  "cachePath":        "./cache",      //path where pre-rendered media items are to be stored
  "mapsLocation":     "./maps",       //path where the video maps of the media collections are stored (thumbnails and image tiles)
  "allowCrossSiteAdministration": false, //see below
  "loginMaxAttempts": 5,              //failed logins after which further attempts are refused for a while (0: never), see below
  "loginLockSeconds": 300             //for how long they are refused, in seconds
}

```

A browser sends the login of DRES (a cookie) along with requests that another website makes to the DRES server. DRES
therefore refuses requests that come from another website and rely on the cookie of an administrator or a judge:
otherwise, any page such a user opens while logged in could act on their behalf. Requests that state the session
themselves (parameter `session`) are not affected, and neither are participants, whose tools may run as web
applications of their own. If the administration of DRES itself is served from another site than the API, set
`allowCrossSiteAdministration` to `true`.

The files in `logs` do not grow without limit: `rest.log` (one line per request) is started anew at 250 MB and
`42.log` at 100 MB; the ten files before the current one are kept (`rest-1.log` is the oldest). `audit.log` is kept
as a whole.

#### Failed logins

After `loginMaxAttempts` failed attempts to log in (5 unless configured otherwise), further attempts **with that user
name from that address** are refused for `loginLockSeconds` (5 minutes), whatever password they come with; the answer
is `429 Too Many Requests` with a `Retry-After` header, and the login page says for how long. The details:

* Failed attempts are counted per user name and address, since the user names of a competition are known to everybody
  who takes part: nobody can keep another team or the administrators from logging in from elsewhere by entering wrong
  passwords for them. Computers that share an address (a room behind one router) share the count for a user name.
  Addresses of the newer kind (IPv6) are counted by their network (`/64`). If DRES runs behind a reverse proxy, it
  sees the address of the proxy for everybody, and the count is in effect per user name.
* A successful login clears the count, and so does a pause of `loginLockSeconds` after the last failed attempt.
  Attempts that are made during a lock do not make it longer. Attempts that arrive at the same moment are checked one
  after the other, so no more passwords are looked at than the limit allows.
* Whoever is logged in stays logged in: a lock is only about new logins.
* Names that do not exist are treated like those that do; the answers do not tell them apart.
* `"loginMaxAttempts": 0` switches the lock off. The log described next is kept in any case.

Administrators find all attempts under **Login Log** in the menu: time, user name, role, address, result (logged in,
wrong password, unknown user, refused during a lock, lock lifted, and logins that were ended from outside, see below)
and the client. The page lists the locks that are
in place with the time that is left, and lifts a lock with *Unlock*. It is for administrators only
(`GET /api/v2/login/log`, `POST /api/v2/login/unlock`). The same is available in the console, which is the way out
should the administrators have locked themselves out; restarting DRES lifts all locks as well:

```
DRES> user logins            (the limits, the locks in place, the latest attempts and who is logged in; -n for more)
DRES> user unlock -u admin   (lifts the locks for a user name; --all for all of them)
```

The latest 50,000 attempts are kept; they are written to `logins.jsonl` in the audit folder (`auditLocation`, one
attempt per line; the file is started anew at 32 MB and the one before it kept as `logins.1.jsonl`) and read again
when DRES starts. Attempts that are refused during a lock make a single entry with their number. A password is never
written anywhere. What somebody types into the field for the user name is, so a password that ends up there by
mistake shows as an unknown user name.

The page shows a page of the log at a time (200, 500, 2000 or 5000 attempts; the latest ones first). As soon as there
is more than one page, buttons above and below the table lead on: _Older_ to the attempts before those on display,
_Newer_ back, _Latest_ to the most recent ones; between them the page says which attempts are on display
("Attempts 501 – 1,000 of 50,000"). A page of earlier attempts stays as it is while new ones arrive. The filter (user,
address, role, result, client, note), _Failed only_ and _Logged in only_ are applied by the server, so they look at
all attempts that are kept, not only at those on display (`GET /api/v2/login/log` with `filter`, `failed`, `active`,
`limit` and `before`). A full log takes about 6 MB of memory.

#### Logging a client off, and the number of logins per user

The login log also shows **who is logged in**: a login that has not ended is marked, the page states the number of
clients that are logged in, and _Logged in only_ lists just those. Each of these rows has a button **Log off**, which,
after a question that names the user, the address and the client, ends the session of that login
(`POST /api/v2/login/logoff` with the number of the entry; for administrators only). The client is not logged in
anymore and has to log in again; until it does, what it sends is refused with `401`, submissions included, and the
answer says why ("You have been logged off by an administrator..."), which the viewer displays. The user is not
locked: a new login is possible at once. The log notes who logged whom off (_Logged off_ by ...). The own login cannot
be ended this way (that is what _Logout_ is for). The sessions themselves are never part of the log or its file.

The **number of logins per user** is a setting of an evaluation: _Number of logins per user_ with the choices 1, 2,
3, 4 and _unlimited_, in the dialog that creates the evaluation and, for synchronous evaluations, under _Settings_ in
the admin view of the evaluation (`loginsPerUser` of the run properties; `0` stands for unlimited). It is **1 unless
something else is chosen**, also for evaluations that exist already (an evaluation for which the former setting _One
login per user_ was switched off is unlimited). While such an evaluation is going on (from its creation until it is
terminated), each of its users, i.e., the members of its teams, can be logged in that many times at once:

* When such a user logs in and has more logins than the number allows, the earliest of them end: **the most recent
  logins are the ones that count** (with 1, the latest login replaces the one before it). A client whose login has
  ended is told so with its next request (`401`, "You have been logged off, because this user has logged in again
  elsewhere. Only the latest login of a user counts.", or "... Only the latest 2 logins of a user count."); if it logs
  in again, it takes the place of another one in turn. Each login that is ended this way is listed in the login log
  (_Ended by a new login_, with the address of the new login), and the submission log names the user whose tool keeps
  submitting with a login that has ended.
* A login is a login, whatever the client: **a viewer in a browser and a retrieval tool that log in separately with
  the same user count as two logins**, also on the same computer. Tabs of one browser share one login. Where
  participants are to use their own viewer next to their tool, choose 2 (or more) for that evaluation.
* Administrators are not affected, nor are judges and viewers (who are no members of teams), so a viewer account can
  be on several screens. Users who take part in no evaluation that is going on are not restricted either.
* When the setting takes effect (the evaluation is created, or a smaller number is chosen), the latest logins of each
  user are kept, as many as the number allows, and the others are ended. A larger number ends no login. For a user of
  several evaluations that are going on, the smallest of their numbers holds.

## First Steps

Using the DRES CLI, the `help` command lists available commands and their usage. If one would like to know more about a certain command `$cmd`, use the argument `-h`: `DRES> $cmd -h`
Following the first steps towards a successful installment of a (distributed) retrieval evaluation campaign. A prerequisit is the previous deployment, see [Setup](#setup) and a running DRES instance.

### Create User

Using the CLI, the following command creates your first _administrator_ user with the username `admin` and the password `password` (**Do not use this user in production**).

```
DRES> user create -u admin -p password -r ADMIN
```

Additional users are required in order to perform an evaluation. At least one user per participating system instance
(i.e. with `-r PARTICIPANT`). To simply have a user to view evaluation runs, but otherwise not interact with the system, 
we recommend to create a viewer user: `-r VIEWER`.

### Create Media Collection

Again, using the CLI one can create the very first media collection, called `first`.
This assumes you already have a folder with multimedia content for the collection at `path/to/media`.


```
DRES> collection create -n first -d "A desription of the collection" -p path/to/media
```

Then, there are several ways to import the actual multimedia content. The easiest way (but might take a while) is to use the scan command:

```
DRES> collection scan -c first -vt mp4
```

Obviously, for an image collection one would replace `-vt mp4` with `-it png` or `-it jpg`. For mixed collections, use both.

#### Video map

In the web frontend, the list of media collections and the page of a collection have a button _Video map_. A video map is a
grid with one thumbnail per video of the collection (a random frame). It is made in two arrangements:

- in the order of the names: the first video at the bottom left, the last one at the top right;
- arranged by colour, so that thumbnails that look alike are next to each other. The thumbnails are described by their
  colours and roughly where these are in the picture, and sorted on the grid with Fast Linear Assignment Sorting (K. U.
  Barthel, N. Hezel, K. Jung, K. Schall: _Improved Evaluation and Generation of Grid Layouts using Distance Preservation
  Quality and Linear Assignment Sorting_, Computer Graphics Forum 42(1), 2023).

Generating the map reads one frame from every video with FFmpeg, which takes a while for a large collection (about 20
minutes for 27,000 videos on a single core; half of the server's processors are used, eight at most); arranging the
videos by colour and drawing both arrangements adds about two minutes to that. It runs in the background, can be
cancelled and continued, and an update after new videos have been added only reads the new ones. The map is stored in the
folder `mapsLocation` (by default `maps` next to `data` and `cache`) as thumbnails plus an image pyramid of tiles per
arrangement, about 40 MB per 1,000 videos; keep that folder when you update DRES. A map that was generated before there
was an arrangement by colour gets it with _Update map_; its thumbnails are kept.

Administrators can show the map in the viewer instead of the scores: in the layouts _Ranked View_ and _Ranked View, fixed
team bar_ of a synchronous evaluation, two buttons at the top right (a map for the order of the names, a palette for the
arrangement by colour) put the task at the top and the map of the collection of the current task below it, tilted back
like a floor. Every submitted video is marked in the colour of its verdict, and every new submission is pointed out: the
view flies to its place, names the user, and returns. When more submissions arrive than the view could fly to, it stays
at the overview and points them out from there.

The bar between the task and the map can be dragged up or down, to give the task less or more of the height of the
window and the map the rest (also with the arrow keys, once the bar has the focus). The browser remembers the choice; a
double click on the bar, or Enter, returns to the automatic height.

A click into a large map goes closer to the region that was clicked; the next click returns to the overview. While the
view is closer in this way, it stays where it is, and new submissions are pointed out from there. A click only goes closer
if that shows the thumbnails at least twice as large as the overview does: on a screen in full HD, that is the case for
maps of more than about 1,000 videos. On a smaller map a click does nothing.

The map is made for the screen that the participants see, so while a task is running it shows nothing that tells them
where the target is:

- If the type of the task hides the results (`HIDDEN_RESULTS`, e.g. textual known-item search), the map shows no
  submissions, only how many there are.
- If the task has a fixed target (a media item or a segment, as in known-item search), the map shows the wrong
  submissions only; the others are counted.
- The labels do not name the videos.

When the task has ended, what was held back appears, the view flies to the correct submissions among it (that is where
the target was), and the labels name the videos, too. Submissions of tasks that are judged (ad-hoc search) are shown as
they arrive, with the verdict once it is there.

### Create Evaluations

**Below instructions require an admin user and are performed in the UI** |
--------------------------------------------------------------------------

The next step is to create an evaluation template. This is done using the web frontend of DRES.
Using your browser, navigate to your DRES address and perform the login using the administrator user created previously.

Then, navigate to _Evaluation Template Builder_ and create a new competition. Follow the instructions there.

### Create Competition Run

An evaluation template serves as the template for one or more _evaluation runs_.
Please keep in mind, that once a _run_ was created, changes on the template are not reflected in that run. The one
exception are the logos of the teams (see _Updating the logos of the teams_ below).

Evaluation runs are created from the _Evaluation Template Overview_ view, where one uses the "Exit" (a running person) button to create a new one.

In a non distributed setting, it might be desirable, that participants cannot view the actual run from the frontend,
but require an external source for the query hints (e.g. a large monitor). This could be achieved by unchecking the corresponding option in the dialog.
A run must be of either type `SYNCHRONOUS` or `ASYNCHRONOUS`. The former has task presentation and task execution syncrhonised for all participants and the latter enables task execution individually per participant.

#### Updating the logos of the teams

A run works with its own copy of the teams of its template, logos included. A team that hands in its logo after the
run was created therefore has it in the template only. _Update team logos_ in the _Settings_ of the admin view of a
(synchronous) run brings such logos to the run: it looks into the evaluation template the run was created from and
takes over every logo that is new there or has been replaced
(`POST /api/v2/evaluation/admin/{evaluationId}/logos`, for administrators only; the request also works for an
asynchronous run).

Afterwards the page says for which teams the logo has been updated, or that there are no new logos, and which teams
still have none. The list of the teams next to it shows the new logos at once. The logos are not kept by browsers;
a viewer that is open shows the new ones once its page is loaded again.

Nothing but logos is changed: the teams of the run, their names, colours and members stay as they were when the run
was created. If the teams of the template are not those of the run anymore, a **warning** lists the differences:

* teams that have another name in the template. Such a team is recognised by its members (or by a name that only
  differs in upper and lower case), provided it is clear which team it is; its logo is updated like the others, under
  the name the team has in the run;
* teams of the run that the template does not have anymore (their logos are not touched), and teams that only the
  template has;
* teams with other members in the template.

For these changes to take effect, a new run has to be created from the template. A logo that has been removed from
the template is not removed from the run.

The run knows which template it was created from. A run from before this was stored finds its template by the time
the template was created (which stays when a template is renamed) or else by its name, if that leads to exactly one
template. If the template has been deleted, nothing is changed, and the page says so. An update that has changed
logos is listed in the change log.

### Runnig the evaluation

As evaluation _operator_, one has to first start the run, then switch to a fitting task and ultimately start the task.
Query hints are displayed as configured to all viewers, once they are all loaded (depending on the setup, this might take a brief moment).
Viewers and participants are shown the message "_Waiting for host to start task_". In case this seems to take too long,
the operator can switch to the admin view and force all participants to be ready, by clicking the red ones.

The text of a task can be made larger or smaller with the buttons _A−_ and _A+_ in the top left corner of the task. The
browser remembers the size, for every text of a task it displays. In the layouts _Ranked View_ and _Ranked View, fixed
team bar_, a text that becomes too large for its box scrolls slowly.

In these two layouts, every tile of the team bar has four numbers for the current task: the correct submissions
(green), the wrong ones (red), those that have not been judged yet (yellow), and those that do not count (grey): ignored
by a rule (the limit of submissions per user, or a correct submission of the user for the same video) or left undecided
by a judge.

#### What participants get to see

While a task runs, a participant gets the submissions of the other teams without what was submitted: who has
submitted when, and the verdict, but neither the video and segment nor the text. This goes for the viewer of a
participant and for everything a participant can request from the API; otherwise the correct answers of the others
could be read from the list of submissions. A team sees its own submissions as they are, and everybody sees
everything once the task has ended. Administrators, judges and viewers (the role of the account that is used for the
projection in the room) see all submissions at all times, unless the task type hides the results from everybody until
the task has ended (task option `HIDDEN_RESULTS`).

Participants never get the target of a task. Of the hint, they get what is displayed at the moment (see the setting
_Participants can see hints_ of an evaluation), and the names of the tasks of an evaluation are visible to them from
the beginning: do not put anything into the name of a task that gives its solution away.

#### Many participants

The server keeps the submissions of the running task in memory, calculates the scores from there, and sends a viewer
only the submissions that have been added or changed since its last request. What it keeps is brought up to date with
every submission and every verdict that is stored; in addition, it is compared with what is stored every 30 seconds
(system property `dres.submissions.reloadMs`, in milliseconds), and a difference is written to the log. The hint of a
task is prepared once for all viewers, so that a video hint does not have to be read and encoded for each of them.

If the server is stopped (or crashes) while a task is running, the task continues after the restart with the time that
was left: its duration is extended by the time the server was not running. Everybody has to log in again. The
submissions that wait for a judge are in the queue again, and what the judges have decided before the restart holds
for the submissions that arrive after it (see _Verdicts of judges hold for the whole task_ below); the judges cannot
change verdicts from before the restart anymore. For a known-item search task, note what this means for the points: the share of the time that enters the
score is calculated with the extended duration, and the time the server was down counts as time that has passed. A
correct submission right after the restart therefore receives fewer points than one right before the server stopped
(by 500 x downtime / new duration). The tasks with judges (AVS) are not scored by time.

#### Winner animation

When a task of a synchronous evaluation has ended, the viewers show, in addition to the correct result, a panel at
the bottom of the window with the best five users of the task (or the best five teams, while the viewer displays team
scores) and how they competed: every one of them comes in with their first submission, the bars grow and shrink as the
scores did in the course of the task, and whoever overtakes moves up. The panel ends with the ranking of the task, the
winner marked, and leaves after a few seconds; all of it takes about ten seconds. The cup button at the top of the
viewer plays it again for as long as the task is the current one.

The scores along the way are calculated by the scorer of the task, from the submissions that had arrived by each
moment and with the verdicts they have now. The animation starts by itself once every submission of the task has a
verdict, so that nobody is shown as the winner while judges are still at work; played with the button before that, it
says that the result is not final. It is on unless it is switched off for the evaluation: when the evaluation is
created, or later under _Settings_ in the admin view of the evaluation, which takes effect with the next task that ends.
On a computer that is set to reduce motion (a setting of the operating system that the browser passes on), the panel
shows the ranking of the task without the race.

The cup button is there already **while the task is running**, as soon as somebody has points in it (i.e., has submitted
something correct; in a task with judges, once a submission has been judged correct). A click plays the same animation
for the task so far: how the scores have developed up to this moment. Since the task is not over, the panel says who is
in the lead instead of naming a winner, and that the result is not final because the task is still running. During the
task, nothing is played by itself; when the task ends, the animation of the result is, as described above. The button
is offered to everybody who sees the scores of the running task in the viewer; what the animation shows is what the
scoreboard and the list of submissions (who, when, correct or wrong) show during the task anyway, also for tasks that
hide what was submitted.

#### Submission log

Administrators find every attempt to submit under **Submission Log** in the menu, the latest first: the time, the
evaluation and the task, the user and the team, what was submitted (media item and segment, or the text), the address
it came from and the client, and what became of it:

* A submission that was taken is listed with the verdict it got when it arrived (correct, wrong, undecidable, awaiting
  verdict), which is what the client was told. If the verdict changes later (a judge decides, an administrator changes
  it), the entry shows the verdict it has now next to it.
* An attempt that was rejected is listed with the reason and the HTTP status of the answer: no task is running, the
  task has ended, a rule of the task (e.g., a duplicate, the limit of submissions), a media item that does not exist, a
  request that is no submission, an evaluation the user is not part of. Such attempts are stored nowhere else. This
  includes attempts that are refused because **nobody is logged in**, e.g., from a tool that still uses its session
  from before a restart of DRES: the entry says whether the request stated no session or one that DRES does not know,
  and where it came from.

The same attempt that is rejected again and again (same user and address, same content, same reason, less than a
minute apart) makes one entry that counts the attempts, so a tool that keeps trying does not flood the log. Of ever
different attempts, twenty per minute and user (or, if nobody is logged in, per address) make entries of their own;
one more entry counts the further ones, so that nobody can push everything else out of the log. The page
fetches the log every three seconds; the filter (user, team, evaluation, task, item, text, result, reason, address)
and _Rejected only_ are applied by the server, so they find entries beyond those on display. The page is for
administrators only (`GET /api/v2/submission/log`).

**Nothing is withheld in this log.** What was submitted is part of every entry, also for a task that hides its
results (task option `HIDDEN_RESULTS`) and is still running: the log is for administrators only, and they are the
ones who have to see what arrives. (The list of the submissions of a task in the admin view of an evaluation and the
video map still hide such submissions until the task has ended, and so does everything participants, judges and
viewers get to see.)

The latest 100,000 entries are kept; they are written to `submissions.jsonl` in the audit folder (`auditLocation`, one
entry per line, an entry that has changed once more; the file is started anew at 128 MB and the one before it kept as
`submissions.1.jsonl`) and read again when DRES starts. The session of a request is never part of an entry. Writing
the file never holds up a submission: it is done by a thread of its own. The files of this log and of the login log
are completed also when DRES is stopped by a signal (e.g., by the service manager) and not with `quit`. A full log
takes about 45 MB of memory and adds one to two seconds to the start of DRES.

The page shows a page of the log at a time (200, 500, 2000 or 5000 entries), with the same buttons as the login log
to go on to the entries before those on display (_Older_), back (_Newer_) and to the most recent ones (_Latest_;
`GET /api/v2/submission/log` with `before`). The filter looks at all 100,000 entries.

**Every entry has a button _View_**: it opens what was submitted the way the judge view shows a submission, i.e., the
segment of the video played in a loop (or the picture, or the text, e.g., the answer to a question), in a frame in
the colour of the verdict (green, red, blue for undecided, grey while there is none), with the user, the task and, if
it has one, its description (`GET /api/v2/submission/log/{id}/view`, for administrators only). For an attempt that
was rejected, it shows what the client has sent, with the reason; the same goes for a submission whose evaluation was
deleted. Where there is nothing that can be played (a video DRES does not know, an attempt that came with nothing, or
from somebody who was not logged in), the dialog says so and lists what the client has sent. Nothing can be rated
there.

A request that cannot be read as a submission is now answered with `400` (it used to be `500`).

#### Verdicts of judges hold for the whole task

In a task with judges (ad-hoc search, question answering), a judge decides about a _segment_ (or an answer text), not
about a single submission. The verdict holds for every submission of that segment in the task:

* the submissions of the segment that **wait in the queue** receive it together with the one the judge has seen, and
* every submission of the segment that **arrives later** receives it on arrival, without a judge (the client is
  told the verdict in the answer to the submission; the judgement overview and the history of the judgement list it
  as rated automatically).

_Automatically rate submissions, waiting and future ones, with_ in the admin view of a synchronous evaluation says
which segments count as the same: _equal segments only_ (the default), or segments of the same video that overlap
_at least 95 %_ or _at least 90 %_. The overlap is the part two segments have in common, as a share of the longer
one, so a short segment inside a long one does not overlap much with it, and submissions of a single time (start =
end) only count if they are equal. The setting can be changed at any time; what waits in the queue is rated at once
with the new setting. Some details:

* A verdict is taken over from a segment **a judge has rated** (or an administrator in the judgement overview), not
  from one that has itself taken a verdict over: verdicts do not wander from segment to segment.
* If a segment overlaps enough with two judged segments whose verdicts differ, a judge decides.
* A segment that is with a judge while an overlapping one is rated is left to that judge. If it comes back to the
  queue without a verdict (the judge has not decided in time), it takes the verdict over then and is not handed
  out again.
* The rules for the number of submissions per member and for repeated items apply to verdicts that are taken over as
  they do to verdicts of judges.
* **After a restart of the server** the verdicts are known again, also in the middle of a task: the server reads
  them from the stored submissions of the task and from the history of its judgement when it loads the task (the log
  says for how many segments). A submission that waited for a judge while its verdict became known receives it then.
  Submissions that a rule has ignored say nothing about their segment. Where an administrator has changed the
  verdicts of single submissions so that those of one segment differ, the segment keeps the verdict from judgement.
  Evaluations from before there was a history of the judgement are restored from the stored submissions alone.
* The verdicts hold for the task as it runs. A task that is started again (_Repeated tasks_) is a new run, whose
  segments are judged anew.

#### Judgement overview

The admin view of an evaluation links to its **Judgement overview** (for administrators only): one tile per
submission that is in judgement, with the user, the task, what was submitted, and whether it waits for a judge, a
judge is looking at it, or it has its verdict. Administrators can select tiles and rate them, and replay the judgement
of a task later. In addition:

* Every tile has a button **View**, which opens the submission as the judge view shows it (as described for the
  submission log above, `GET /api/v2/evaluation/admin/{evaluationId}/judge/view/{answerSetId}`). In the live overview
  of an evaluation that is going on, a submission that still waits for its verdict can be rated right there as
  correct, wrong or undecided; in a replay it can only be looked at. A submission that is in judgement can be viewed
  also if its task hides its results (the overview lists it anyway).
* The bar above the tiles **sorts and filters** them: _Sort by_ arrival (as before), submitted item (the name of the
  video, then the start of the segment), user, team, task, state or judge, in either direction; _Show_ all, those
  waiting for a judge, those with a judge, or those with a verdict; and a filter for the user, team, task, item, text
  or judge (several words: all of them have to match). Submissions that arrive go to their place in the chosen order.
  _Select all_ selects the tiles on display, and what is filtered out is not selected. _Reset_ shows everything in
  the order of arrival again.

#### Change log

Administrators find under **Change Log** in the menu who has changed what and when, the latest first:

* **Evaluation templates**: created, copied, imported and deleted templates, and for each time a template is saved
  what was changed in it: tasks that were added, modified (with what: name, duration, group, type, collection, target,
  hints, when a hint is shown, comment) or deleted, the order of the tasks, task groups and task types, teams (name, colour,
  logo, members) and team groups, judges and viewers, the name and the description of the template. Saving a template
  without changes notes nothing. The line of an entry in the list only says that the target or the hints of a task
  were changed, not what they are; that is in the details of the entry (see _View_ below).
* **Evaluations**: created, started, terminated and deleted evaluations, tasks that were started, aborted or
  switched (next, previous, a certain task), the time of a running task that was adjusted, settings that were changed
  (with the old and the new value), and verdicts that an administrator has set or changed. Tasks that end by
  themselves (their time is over, or all teams have their correct submissions) are noted without a user.

Every entry has a button **View** that opens the change in detail:

* What was **modified** is shown side by side, _Before_ and _After_, a line for each thing that is different: of a
  task its name, group, type, duration, media collection, comment, its target (the media item by name with its
  segment, the text, or that judges decide) and each hint (the text, video or image and from when until when it is
  shown); of a team its name, colour and members; of a task type its options and settings; the name and description
  of the template, the order of the tasks, the judges and viewers; of an evaluation its settings, the duration of a
  running task, the task it was switched from and to, and a verdict an administrator has changed (with the task, the
  user and team, and the answer).
* What was **added**, **created** or **deleted** is listed with everything it is or was (a deleted task with its
  target and hints, a deleted template with its tasks and teams). When many things of a kind change with one save
  (e.g., a bulk upload of teams), the details have a line for each of them.
* What was **started** or **stopped** says which task it was, where it stands among the tasks, how long it lasts, how
  it ended (aborted, its time was over, all teams had their correct submissions), how long it ran and how many
  submissions it got.

The details are what an administrator sees in the template builder anyway, and like the change log itself they are
for administrators only (`GET /api/v2/change/log/{id}`; participants, judges and viewers get 401). The list of the
log (`GET /api/v2/change/log`) does not contain them. Entries from before this version have no details; _View_ then
shows the entry and says so.

The page fetches the log every five seconds; _All / Templates / Evaluations_ and the filter (user, name of the
template or evaluation, what was changed, the line under _Details_) are applied by the server, so they find entries
beyond those on display. The name of a template leads to the template builder, and so does _Open the template_ in the
details of a change. The latest 10,000 changes are kept; they are written with their details to `changes.jsonl` in
the audit folder (`auditLocation`, one change per line; the file is started anew at 32 MB and the one before it kept
as `changes.1.jsonl`) and read again when DRES starts. Since the details name targets and hints of tasks, this file
is as confidential as the database of DRES, next to which it lies. The details of an entry are limited to 250 lines
and 60,000 characters, a single value to 4,000 characters; a logo is only said to be new, the picture is not kept.
Changes that were made before the change log existed are not in the log.

With seven items, the menu of the administrators shows its labels in full in windows of 1800 px and wider, with
shorter names (_Templates_, _Users_, _Collections_) from 1440 px, and as icons with tooltips below that.

## Examples and API Usage

We provide a [bunch of examples](https://github.com/dres-dev/Client-Examples) on how to use the DRES OpenApi specifications for various languages.
It is recommended that all programmatic interaction with the DRES server is done via generated code, similar as showcased in the examples.

## Submission

**Notice:** We strongly recommend the usage of the [client OpenApi Specification](doc/oas-client.json) to generate the code to submit (and generally interact with the server)!

**Notice:** With version 2.0.0, we provide a new POST submission endpoint which is more flexible than the legacy GET one.
That is, for version 2.0.0 the legacy submission endpoint remains in the API version 1 and is deprecated. We highly encourage to move to the new POST-based endpoint.

---

For legacy reasons, we provide further information below:

In order to submit a result to be evaluated, the submission endpoint is accessed via HTTP(S) in one of the following ways:
- http(s)://{server}/api/v1/submit?*item*={item} where {item} is the identifier for the retrieved media item
- http(s)://{server}/api/v1/submit?*item*={item}&*shot*={shot} where {shot} is the identifier for a pre-defined temporal segment within the {item}
- http(s)://{server}/api/v1/submit?*item*={item}&*frame*={frame} where {frame} is the frame number within the {item}, in case it is a video
- http(s)://{server}/api/v1/submit?*item*={item}&*timecode*={timecode} where {timecode} is a temporal position within the {item} in the form HH:MM:SS:FF. In case just a plain number is passed, the behavior is equivalent to passing the same value as {frame}

In case no session cookie is passed as part of the request, an additional *session* parameter can be passed to transmit the session id token. The session id can be found via the UI in the User Profile, accessible via the top-right menu. Alternatively, the information about the currently authenticated user, including the session token, can be accessed via http(s)://{server}/api/v1/user which will return the information in JSON format.

## Interaction Logging

**Notice:** We strongly recommend the usage of the [client OpenApi Specification](doc/oas-client.json) to generate the code to submit logging information (and generally interact with the server)!

Analogously to the VBS server, the logging of interaction sequences and complete result lists is supported. The specification of the messages can be found in [this working document](https://www.overleaf.com/read/rppygxshvhrn) as well as the OpenApi specifications.



## Known Issues

### Backend

_none_

### Frontend

* Task duration greater than `9999999` break things. Do not use such long tasks.
* Safari is NOT supported


