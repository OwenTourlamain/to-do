"""A demo copy of the app, filled with a made-up household and months of history.

    python scripts/demo.py          start it on http://127.0.0.1:8001 (filled in the first time)
    python scripts/demo.py reset    put the sample data back as it was, dated from today

It keeps its own database in data/demo and never opens any other, whatever the
environment says. Nothing in the app itself refers to this file, and the Docker
image doesn't include it.

The history is made by living through it: the same services the app uses are
called with a `now` in the past, so the result is what real use would have left.
"""

import argparse
import os
import random
import sqlite3
import tempfile
from collections.abc import Sequence
from contextlib import closing
from datetime import UTC, date, datetime, time, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

from todo_server.clock import utc_now
from todo_server.db import Database, UnitOfWork
from todo_server.ids import uuid7
from todo_server.models import Behaviour, CompletionSource, Task, TaskStatus, User, UserRole
from todo_server.services import tasks as service
from todo_server.services.tasks import TaskDetails
from todo_server.services.users import add_user

SERVER_DIR = Path(__file__).resolve().parent.parent
DEMO_DIR = SERVER_DIR / "data" / "demo"
PORT = 8001
TIMEZONE = "Europe/London"
WEB = CompletionSource.WEB


class Household:
    """Writes sample tasks as they would have been used. Days count back from today."""

    def __init__(self, uow: UnitOfWork, now: datetime) -> None:
        self.uow = uow
        self.now = now
        self.tz = ZoneInfo(TIMEZONE)
        self.today = now.astimezone(self.tz).date()
        self.random = random.Random(8001)  # the same household every time
        self.user: User

    def person(self, name: str, *, role: UserRole = UserRole.MEMBER) -> None:
        """Add someone. The tasks that follow are theirs."""
        joined = self.moment(200)
        if role is UserRole.MEMBER:
            self.user = add_user(self.uow, name, now=joined, timezone=TIMEZONE)
            return
        self.user = User(
            id=uuid7(),
            name=name,
            role=role,
            timezone=TIMEZONE,
            created_at=joined,
            updated_at=joined,
        )
        self.uow.users.add(self.user)

    def moment(self, days_ago: int, hour: int = 9) -> datetime:
        """Around that hour on that day, but never later than now."""
        return self._around(self.today - timedelta(days=days_ago), hour)

    def _around(self, day: date, hour: int) -> datetime:
        at = time(hour, self.random.randrange(60))
        return min(datetime.combine(day, at, tzinfo=self.tz).astimezone(UTC), self.now)

    def weekday(self, days_ago: int) -> str:
        """That day's name in a repeat rule, so that a weekly task lands on it."""
        return (self.today - timedelta(days=days_ago)).strftime("%a")[:2].upper()

    def once(
        self,
        title: str,
        *,
        made: int,
        due: int | None = None,
        at: time | None = None,
        show: int | None = None,
        important: bool = False,
        fixed: bool = False,
        notes: str | None = None,
        done: int | None = None,
        note: str | None = None,
        hold: str | None = None,
        until: int | None = None,
    ) -> None:
        """`due` and `until` are days from now; `made` and `done` are days ago."""
        details = TaskDetails(
            title=title,
            notes=notes,
            due_date=self.today + timedelta(days=due) if due is not None else None,
            due_time=at,
            show_days_before=show,
            important=important,
            fixed_date=fixed,
        )
        task = self._create(details, made)
        if done is not None:
            when = self.moment(done, self.random.randint(9, 21))
            service.complete_task(self.uow, self.user, task.id, now=when, source=WEB, note=note)
        self._hold(task, made, hold, until)

    def repeating(
        self,
        title: str,
        *,
        since: int,
        rule: str | None = None,
        after: str | None = None,
        at: time | None = None,
        show: int | None = None,
        important: bool = False,
        fixed: bool = False,
        notes: str | None = None,
        hour: int = 18,
        late: int = 0,
        skip: float = 0,
        skip_note: str | None = None,
        remarks: Sequence[str] = (),
        stop: int | None = None,
        hold: str | None = None,
        until: int | None = None,
    ) -> None:
        """Done each time it came round: around `hour` or its own time, up to `late` days late.

        `stop` leaves the first turn due that many days ago, or since, undone.
        """
        details = TaskDetails(
            title=title,
            notes=notes,
            behaviour=Behaviour.RECURRING,
            due_date=self.today - timedelta(days=since),
            due_time=at,
            repeat_rule=rule,
            repeat_after=after,
            show_days_before=show,
            important=important,
            fixed_date=fixed,
        )
        task = self._create(details, since + 1)
        while task.status is TaskStatus.ACTIVE and task.due:
            day = task.due.at.astimezone(self.tz).date()
            if stop is not None and day >= self.today - timedelta(days=stop):
                break
            if task.due.all_day:
                day += timedelta(days=self.random.randint(0, late))
                when = datetime.combine(day, time(hour, self.random.randrange(60)), tzinfo=self.tz)
            else:
                when = task.due.at + timedelta(minutes=self.random.randint(1, 50))
            if when >= self.now:
                break
            if self.random.random() < skip:
                task = service.skip_task(
                    self.uow, self.user, task.id, now=when, source=WEB, note=skip_note
                )
            else:
                task = service.complete_task(
                    self.uow, self.user, task.id, now=when, source=WEB, note=self._remark(remarks)
                )
        self._hold(task, 6, hold, until)

    def routine(
        self,
        title: str,
        *,
        every: str,
        days: float,
        last: float | None,
        since: int = 0,
        hour: int = 19,
        important: bool = False,
        notes: str | None = None,
        remarks: Sequence[str] = (),
        hold: str | None = None,
        until: int | None = None,
    ) -> None:
        """Done roughly every `days` days since then, and most recently `last` hours ago."""
        task = self._create(
            TaskDetails(
                title=title,
                notes=notes,
                behaviour=Behaviour.HABIT,
                target_interval=every,
                important=important,
            ),
            since + 1,
        )
        if last is not None:
            latest = self.now - timedelta(hours=last)
            start = self.moment(since, 0)
            times = [latest]
            at = latest
            while (at := at - timedelta(days=days * self.random.uniform(0.75, 1.35))) > start:
                snapped = self._around(at.astimezone(self.tz).date(), hour) if days >= 1 else at
                if snapped < times[-1]:
                    times.append(snapped)
            for when in reversed(times):
                service.complete_task(
                    self.uow, self.user, task.id, now=when, source=WEB, note=self._remark(remarks)
                )
        self._hold(task, 0, hold, until)

    def project(
        self,
        title: str,
        *,
        made: int,
        notes: str | None = None,
        first_step: str | None = None,
        log: Sequence[tuple[int, str, str | None]] = (),
        done: int | None = None,
        note: str | None = None,
        hold: str | None = None,
        until: int | None = None,
    ) -> None:
        """`log` is (days ago, what was done, the next step after that)."""
        task = self._create(
            TaskDetails(
                title=title, notes=notes, behaviour=Behaviour.SOMEDAY, next_step=first_step
            ),
            made,
        )
        for days_ago, what, next_step in log:
            service.log_progress(
                self.uow,
                self.user,
                task.id,
                what,
                now=self.moment(days_ago, self.random.randint(10, 21)),
                source=WEB,
                next_step=next_step or "",
            )
        if done is not None:
            when = self.moment(done, 21)
            service.complete_task(self.uow, self.user, task.id, now=when, source=WEB, note=note)
        self._hold(task, 1, hold, until)

    def _create(self, details: TaskDetails, days_ago: int) -> Task:
        return service.create_task(self.uow, self.user, details, now=self.moment(days_ago, 8))

    def _hold(self, task: Task, days_ago: int, reason: str | None, until: int | None) -> None:
        if reason is None:
            return
        day = self.today + timedelta(days=until) if until else None
        when = self.moment(days_ago, 23) if days_ago else self.now
        service.wait_for(self.uow, self.user, task.id, now=when, reason=reason, until=day)

    def _remark(self, remarks: Sequence[str]) -> str | None:
        return self.random.choice(remarks) if remarks and self.random.random() < 0.12 else None


def fill(uow: UnitOfWork, now: datetime) -> None:
    """The sample household: a busy adult, a partner, a teenager and someone who just joined."""
    home = Household(uow, now)
    _nell(home)
    _rafi(home)
    _bea(home)
    home.person("Gus")


def _nell(home: Household) -> None:
    home.person("Nell", role=UserRole.ADMIN)

    # Needs attention
    home.once(
        "Renew the car insurance",
        made=30,
        important=True,
        due=-3,
        notes="Quote from last year is in the blue folder. Check whether Rafi is still a named "
        "driver.",
    )
    home.once("Send back the shoes that didn't fit", made=24, due=-16)
    home.once("Ring the dentist about Bea's appointment", made=5, due=-1, at=time(16, 30))
    home.once("Wrap Aunt Jo's present", made=6, due=0)
    home.once(
        "Put the garden waste bin out", made=2, due=0, at=time(20, 0), important=True, fixed=True
    )
    home.once(
        "Pack for the weekend away",
        made=12,
        due=2,
        show=4,
        notes="- Walking boots\n- Chargers\n- The good coffee\n- Bea's inhaler\n- Dog lead and "
        "towel\n- Board games\n- Something for breakfast on the first morning",
    )
    home.once("Reply to the school about the spring trip", made=4, due=5, show=7)

    # Undated
    home.once("Clean the oven", made=70)
    home.once("Find a home for the spare desk", made=41, notes="Maybe offer it to next door first")
    home.once("Replace the bulb on the landing", made=9)
    home.once(
        "Work out why the upstairs radiators take so much longer to warm up than the ones "
        "downstairs, and whether bleeding them again would be enough",
        made=18,
    )

    # Later
    home.once("Book the MOT", made=20, due=19, show=7)
    home.once("Eye test", made=33, due=11, at=time(10, 40), notes="Bring the old glasses")
    home.once("Renew passport", made=60, due=140, show=60)
    home.once("Order tulip bulbs", made=15, due=260)

    # On hold
    home.once("Fix the garden gate", made=28, hold="New hinges", until=6)
    home.once("Claim back the cancelled train", made=17, hold="Reply from the train company")

    # Repeating
    home.repeating(
        "Pay the credit card",
        since=170,
        rule="FREQ=MONTHLY;BYMONTHDAY=28",
        show=5,
        important=True,
        fixed=True,
        hour=9,
    )
    home.repeating(
        "Put the recycling out",
        since=140,
        rule=f"FREQ=WEEKLY;BYDAY={home.weekday(-1)}",
        at=time(19, 30),
        show=1,
        fixed=True,
        skip=0.08,
        skip_note="Collection cancelled",
        remarks=("Bin was overflowing", "Added next door's boxes"),
    )
    home.repeating(
        "Weekly food shop",
        since=133,
        rule=f"FREQ=WEEKLY;BYDAY={home.weekday(2)}",
        skip=0.1,
        skip_note="Enough in the freezer",
        stop=2,
        remarks=("Forgot the milk", "Went to the market instead"),
    )
    home.repeating(
        "Take vitamins", since=120, rule="FREQ=DAILY", at=time(8, 0), skip=0.06, skip_note="Forgot"
    )
    home.repeating(
        "Change the water filter",
        since=150,
        after="P1M",
        late=6,
        stop=10,
        notes="Spare filters are under the sink",
    )
    home.repeating("Backup the family photos", since=160, after="P3W", late=4, hour=21)
    home.repeating(
        "Worm the dog",
        since=175,
        after="P3M",
        show=7,
        late=2,
        remarks=("Hidden in cheese",),
    )
    home.repeating(
        "Yoga class",
        since=100,
        rule=f"FREQ=WEEKLY;BYDAY={home.weekday(4)}",
        at=time(18, 30),
        skip=0.2,
        skip_note="Not feeling up to it",
        hold="Teacher is away",
        until=16,
    )
    home.repeating(
        "Finish the course of antibiotics", since=50, rule="FREQ=DAILY;COUNT=7", at=time(9, 0)
    )

    # Routines
    home.routine(
        "Clean the litter tray",
        every="P1D",
        days=1.0,
        last=19,
        since=90,
        remarks=("Changed all of the litter", "New bag needed soon"),
    )
    home.routine("Water the houseplants", every="P5D", days=5.5, last=24 * 9, since=150, hour=10)
    home.routine("Walk the dog", every="PT12H", days=0.5, last=2.4, since=45)
    home.routine("Wash the bedding", every="P2W", days=15, last=24 * 6, since=170, hour=11)
    home.routine("Ring Mum", every="P1W", days=8, last=24 * 12, since=160, hour=20)
    home.routine("Hoover downstairs", every="P4D", days=4.5, last=24 * 3, since=130, hour=17)
    home.routine("Descale the kettle", every="P2M", days=66, last=24 * 47, since=180, hour=11)
    home.routine("Stretch for ten minutes", every="P1D", days=1, last=None, since=3)
    home.routine(
        "Go for a run",
        every="P3D",
        days=3.5,
        last=24 * 15,
        since=120,
        hour=7,
        remarks=("5k", "Wet but good", "Knee a bit sore"),
        hold="Resting a sore knee",
        until=9,
    )

    # Projects
    home.project(
        "Redecorate the spare room",
        made=95,
        notes="Keep it light. The bed stays where it is.",
        first_step="Empty the wardrobe",
        log=[
            (88, "Emptied the wardrobe and took four bags to the charity shop.", "Strip the paper"),
            (61, "Stripped two walls. The one by the window is going to need filling.", None),
            (40, "Stripped the rest and filled the holes.", "Sand the filler, then prime"),
            (
                9,
                "Sanded and primed everything. Picked a colour for the walls and ordered two tins, "
                "plus a small one of white for the skirting.",
                "First coat on the walls, starting behind the door",
            ),
        ],
    )
    home.project(
        "Learn the ukulele",
        made=130,
        log=[
            (120, "Tuned it, and learned C, F and G7.", "Practise changing between them"),
            (74, "Can get through a whole song slowly.", "Try a song with E minor in it"),
        ],
    )
    home.project(
        "Family recipe book",
        made=52,
        notes="One page for each recipe, with a photo and who it came from.",
        log=[(2, "Typed up Gran's three puddings.", "Ask Uncle Pete for the curry recipe")],
    )
    home.project("Sort out the photos from 2019", made=21, first_step="Delete the duplicates")
    home.project("Build a cold frame for the garden", made=6)
    home.project(
        "Insulate the loft",
        made=110,
        log=[(80, "Measured up: 42 square metres.", "Choose between the two quotes")],
        hold="Grant application",
        until=35,
    )
    home.project(
        "Make a quilt for the baby",
        made=165,
        log=[
            (150, "Cut all the squares.", "Lay them out"),
            (118, "Pieced the top.", "Quilting"),
            (71, "Finished the quilting.", "Binding"),
        ],
        done=55,
        note="Bound, washed and posted. They love it.",
    )
    home.project("Set up a vegetable patch", made=190, done=99, note="First beans picked")

    # Done
    for title, made, done in (
        ("Book the boiler service", 12, 1),
        ("Return the library books", 9, 2),
        ("Buy stamps", 6, 4),
        ("Order more dog food", 8, 5),
        ("Fix the dripping tap", 32, 7),
        ("Send Pete a birthday card", 21, 11),
        ("Cancel the magazine subscription", 48, 13),
        ("Pick up the dry cleaning", 19, 16),
        ("Bleed the radiators", 40, 22),
        ("Descale the shower head", 58, 27),
        ("Get a new washing-up bowl", 33, 30),
        ("Update the emergency contacts at school", 45, 38),
        ("Clear the gutters", 80, 44),
        ("Book the kennels", 72, 51),
        ("Sew the button back on the blue coat", 90, 57),
        ("Tax return", 150, 63),
        ("Replace the smoke alarm battery", 66, 65),
        ("Swap to the winter duvet", 85, 72),
        ("Service the lawnmower", 160, 88),
        ("Take the old paint to the tip", 140, 96),
        ("Compare energy tariffs", 125, 109),
        ("Get travel money", 135, 131),
        ("Paint the fence", 185, 144),
    ):
        home.once(title, made=made, done=done)
    home.once("Vet: yearly jabs", made=40, due=-20, at=time(9, 15), done=20, note="All fine, 14kg")


def _rafi(home: Household) -> None:
    home.person("Rafi")
    home.once("Collect the parcel from the depot", made=3, due=-1, notes="Take some ID")
    home.once("Send the invoice for the school job", made=2, due=0)
    home.once("Buy a present for Nell", made=20, due=8, show=14)
    home.once("Take the bike in for a service", made=36)
    home.once("Car: new front tyres", made=10, due=13)
    home.once("Hang the hallway mirror", made=26, hold="Borrow a masonry drill")
    home.repeating(
        "Mow the lawn", since=170, after="P2W", late=5, hour=15, hold="Too cold to grow", until=70
    )
    home.repeating(
        "Submit timesheet",
        since=150,
        rule="FREQ=WEEKLY;BYDAY=FR",
        at=time(16, 0),
        skip=0.05,
        skip_note="On holiday",
    )
    home.repeating("Check the tyre pressures", since=140, after="P1M", late=8, hour=10)
    home.repeating("Pay the window cleaner", since=112, rule="FREQ=WEEKLY;INTERVAL=4", show=2)
    home.routine("Clean the coffee machine", every="P1W", days=8, last=24 * 2, since=120, hour=9)
    home.routine("Sharpen the kitchen knives", every="P1M", days=36, last=24 * 40, since=170)
    home.routine("Empty the dehumidifier", every="PT24H", days=1.1, last=31, since=40)
    home.project(
        "Restore the old record player",
        made=100,
        log=[
            (77, "Took it apart and cleaned it. The belt has perished.", "Find a new belt"),
            (12, "New belt fitted, and it spins.", "Replace the stylus"),
        ],
    )
    home.project("Write the walking guide", made=64, first_step="List the ten best routes")
    for title, made, done in (
        ("Fix the shed roof", 50, 3),
        ("Sell the roof box", 44, 18),
        ("Renew breakdown cover", 39, 34),
        ("Rewire the lamp", 90, 60),
    ):
        home.once(title, made=made, done=done)


def _bea(home: Household) -> None:
    home.person("Bea")
    home.once("History essay", made=8, due=1, show=5, notes="1,000 words on the canals")
    home.once("Return Maya's jumper", made=11)
    home.once("Ask about the Saturday job", made=4)
    home.repeating(
        "Pack swimming kit",
        since=90,
        rule=f"FREQ=WEEKLY;BYDAY={home.weekday(-2)}",
        show=1,
        remarks=("Goggles are missing",),
    )
    home.routine("Tidy my room", every="P1W", days=11, last=24 * 17, since=110, hour=16)
    home.routine("Piano practice", every="P2D", days=2.4, last=22, since=100, hour=17)
    home.project(
        "Short film",
        made=45,
        log=[(30, "Finished the script.", "Find someone to play the ghost")],
    )
    home.once("Design the poster for the concert", made=25, done=14)


def reset(directory: Path, now: datetime) -> None:
    """Replace the demo database's contents, even while the demo is running."""
    directory.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as scratch:
        fresh = Path(scratch) / "todo.db"
        database = Database(f"sqlite:///{fresh}")
        try:
            database.migrate()
            with database.unit_of_work() as uow:
                fill(uow, now)
        finally:
            database.close()
        with (
            closing(sqlite3.connect(fresh)) as source,
            closing(sqlite3.connect(directory / "todo.db", timeout=10)) as target,
        ):
            source.backup(target)


def run() -> None:
    import uvicorn

    os.environ.pop("DATABASE_URL", None)
    os.environ.update(DATA_DIR=str(DEMO_DIR), RELEASE_CHANNEL="demo", APP_TIMEZONE=TIMEZONE)
    uvicorn.run(
        "todo_server.app:create_app",
        factory=True,
        host="127.0.0.1",
        port=PORT,
        reload=True,
        reload_dirs=[str(SERVER_DIR / "src")],
    )


def main() -> None:
    parser = argparse.ArgumentParser(description="A demo copy of the app with sample data.")
    parser.add_argument("command", nargs="?", choices=["run", "reset"], default="run")
    command = parser.parse_args().command
    if command == "reset" or not (DEMO_DIR / "todo.db").exists():
        reset(DEMO_DIR, utc_now())
        print("The demo has fresh sample data.")
    if command == "run":
        run()


if __name__ == "__main__":
    main()
