import {AfterViewInit, Component, HostListener, Input, NgZone, OnDestroy, ViewChild} from '@angular/core';
import {BehaviorSubject, combineLatest, interval, Observable, of, Subscription, timer} from 'rxjs';
import {ActivatedRoute, Router} from '@angular/router';
import {catchError, exhaustMap, filter, map, switchMap, take, withLatestFrom} from 'rxjs/operators';
import {JudgementMediaViewerComponent} from './judgement-media-viewer.component';
import {MatSnackBar} from '@angular/material/snack-bar';
import { HttpErrorResponse, HttpResponse } from '@angular/common/http';
import {animate, keyframes, state, style, transition, trigger} from '@angular/animations';
import {MatDialog} from '@angular/material/dialog';
import {JudgementDialogComponent} from './judgement-dialog/judgement-dialog.component';
import {JudgementDialogContent} from './judgement-dialog/judgement-dialog-content.model';
import {ApiJudgement, ApiJudgementActivity, ApiJudgementRequest, ApiRole, ApiVerdictStatus, JudgementService} from '../../../openapi';
import {AuthenticationService} from '../services/session/authentication.sevice';

/** A line of the display of what the other judges are doing. */
export interface JudgeActivityLine {
    id: number;
    text: string;
    verdict: ApiVerdictStatus;
    /** The time at which the line disappears. */
    expires: number;
    /** The time in milliseconds after which the line starts to fade, counted from its appearance. */
    fadeAfter: number;
}

/**
 * This component polls the server for submissions that await judgement, shows them one at a time and sends the
 * verdict of the judge.
 *
 * A submission that has been handed to a judge is reserved for that judge on the server for a limited time (one
 * minute). The judge keeps it for as long as there is any input (mouse, keyboard, touch): the component then
 * tells the server that the judge is still there. Without any input for {@link timeout} seconds, the submission goes
 * back to the queue and judging is paused until the judge returns.
 */
@Component({
    selector: 'app-judgement-viewer',
    templateUrl: './judgement-viewer.component.html',
    styleUrls: ['./judgement-viewer.component.scss'],
    animations: [
        trigger('newDescBg', [
            state('known', style({ backgroundColor: 'transparent' })),
            state('fresh', style({ backgroundColor: 'transparent' })),
            transition('known => fresh', [
                animate('3s', keyframes([
                    style({ backgroundColor: 'transparent', offset: 0 }),
                    style({ backgroundColor: '#FFFFFF', offset: 0.2 }),
                    style({ backgroundColor: 'transparent', offset: 1 }),
                ])),
            ]),
        ]),
    ],
    standalone: false
})
export class JudgementViewerComponent implements AfterViewInit, OnDestroy {
    /** The kinds of input that show that the judge is there. */
    private static readonly ACTIVITY_EVENTS = ['mousemove', 'mousedown', 'keydown', 'wheel', 'touchstart', 'scroll'];

    /** The server is told at most this often that the judge is still working on a submission (milliseconds). */
    private static readonly KEEP_ALIVE_INTERVAL = 10000;

    /**
     * A verdict is only accepted once the submission has been on display for this long (milliseconds). This keeps
     * a double click, or a key that is held down, from judging the next submission before the judge has seen it.
     */
    private static readonly MIN_VIEW_TIME = 600;

    /** For this long the page shows, by the colour of its background, which verdict the judge has just given (milliseconds). */
    static readonly FLASH_TIME = 500;

    /** How the verdicts are named and marked while the page shows them. */
    private static readonly FLASHES: { [verdict: string]: { label: string; symbol: string } } = {
        CORRECT: { label: 'Right', symbol: '✓' },
        WRONG: { label: 'Wrong', symbol: '✗' },
        UNDECIDABLE: { label: 'Unclear', symbol: '?' },
    };

    /** How often the verdicts of the other judges are asked for (milliseconds). */
    private static readonly ACTIVITY_INTERVAL = 1000;

    /**
     * How long a verdict of another judge stays on display, counted from the moment it appears (milliseconds), and
     * how long it takes to fade at the end of that time.
     */
    private static readonly ACTIVITY_DISPLAY_TIME = 2000;
    private static readonly ACTIVITY_FADE_TIME = 400;

    /** A verdict that is older than this when the view learns about it is not shown anymore (milliseconds). */
    private static readonly ACTIVITY_MAX_AGE = 5000;

    /**
     * The server is asked whether the submission on display is still reserved for this judge when it was last asked
     * (or told) this long ago (milliseconds). The view looks once per second, so this means every three seconds.
     * The submission is not reserved anymore once an administrator has rated it, or once it has gone back to the queue.
     */
    private static readonly RESERVATION_CHECK_INTERVAL = 2500;

    /**
     * How many verdicts are kept at most. The display itself shows the latest few (see the style sheet); older ones
     * have rolled out of it at the top by the time they are dropped here.
     */
    private static readonly ACTIVITY_LINES = 8;

    status: 'fresh' | 'known' = 'known';

    @Input() debug = false;
    @Input() pollingFrequency = 1000;
    /** Seconds without any input of the judge after which judging is paused. */
    @Input() timeout = 60;
    /** Seconds before judging is paused, at which the judge is warned. */
    @Input() warnBefore = 15;
    @ViewChild(JudgementMediaViewerComponent) judgePlayer: JudgementMediaViewerComponent;
    observableJudgementRequest: BehaviorSubject<ApiJudgementRequest> = new BehaviorSubject<ApiJudgementRequest>(null);
    judgementRequest: ApiJudgementRequest;
    prevDescHash: number;
    noJudgementMessage = '';
    isJudgmentAvailable = false;
    isNewJudgementDesc = false;
    /** The submission that was judged last. The judge can go back to it and change the verdict. */
    previousJudgementRequest: ApiJudgementRequest | null = null;
    /** True, while the judge is changing the verdict for the previous submission. */
    revising = false;

    /**
     * The number of verdicts this judge has given for the task they are judging (as far as this page knows): with the
     * first one, a button to the page of their verdicts appears. And the validator of that task, by which a new task
     * is noticed.
     */
    ownVerdicts = 0;
    private ownValidator: string | null = null;
    private ownSubscription: Subscription | null = null;

    openSubmissions = new BehaviorSubject(0);
    pendingSubmissions = new BehaviorSubject(0);

    /** The most recent verdicts of the other judges, oldest first. */
    activityLines: JudgeActivityLine[] = [];

    private runId: Observable<string>;
    private requestSub: Subscription;
    private statusSub: Subscription;
    private activitySub: Subscription;
    private deadMansSwitchSub: Subscription;
    /** The number of the last verdict of the judges that has been seen; null as long as none has been seen. */
    private lastActivityId: number | null = null;
    /** Seconds since the last input of the judge. */
    private deadMansSwitchTime = 0;
    /** The submission that was on display when the judge went back to the previous one. It is shown again afterwards. */
    private interruptedRequest: ApiJudgementRequest | null = null;
    /** The time at which the submission on display appeared. */
    private shownAt = 0;
    /** True, if there was input of the judge since the server was last told that the judge is there. */
    private activity = false;
    /** The time at which the server was last told that the judge is there, or handed out a submission. */
    private lastKeepAlive = 0;
    /** The time at which the server was last asked whether the submissions of this judge are still reserved. */
    private lastReservationCheck = 0;

    /** Called for every input of the judge; runs outside of Angular, because mouse movements are frequent. */
    private readonly onActivity = () => {
        this.deadMansSwitchTime = 0;
        this.activity = true;
    };

    /**
     * The address of the judgement overview of this evaluation, if the user is an administrator; null for everybody
     * else. The overview itself is for administrators only (route and server), so judges are not offered the link.
     */
    overviewLink: Observable<string[] | null>;

    /** Where the judge finds the verdicts they have given for the task; see {@link ownVerdicts}. */
    ownLink: Observable<string[] | null>;

    constructor(
        private judgementService: JudgementService,
        private activeRoute: ActivatedRoute,
        private snackBar: MatSnackBar,
        private router: Router,
        private dialog: MatDialog,
        private zone: NgZone,
        private authenticationService: AuthenticationService
    ) {
        this.overviewLink = combineLatest([
            /* Who the user is may not be known (e.g., the session has ended): then there is no link. */
            this.authenticationService.user.pipe(catchError(() => of(null))),
            this.activeRoute.params
        ]).pipe(
            map(([user, params]) => (user?.role === ApiRole.ADMIN && params?.runId ? ['/evaluation/judgement', params.runId] : null))
        );
        this.ownLink = this.activeRoute.params.pipe(map((params) => (params?.runId ? ['/judge', params.runId, 'verdicts'] : null)));
        /*
         * The judge may have given verdicts for the task before this page was opened (they come back from the page of
         * their verdicts, or have reloaded): the server knows. From then on, the page counts them itself.
         */
        this.ownSubscription = this.activeRoute.params.pipe(
            filter((params) => !!params?.runId),
            switchMap((params) => this.judgementService.getApiV2EvaluationByEvaluationIdJudgeOwn(params.runId).pipe(catchError(() => of(null))))
        ).subscribe((own) => {
            if (own != null && own.length > 0 && own.length > this.ownVerdicts) {
                this.ownVerdicts = own.length;
                this.ownValidator = own[0].validator;
            }
        });
    }

    /**
     * The number of seconds after which the submission on display goes back to the queue, because there was no input
     * of the judge. Null, as long as that is more than {@link warnBefore} seconds away.
     */
    get inactivityWarning(): number | null {
        const left = this.timeout - this.deadMansSwitchTime;
        return this.isJudgmentAvailable && left <= this.warnBefore ? Math.max(left, 0) : null;
    }

    /**
     * True, if the judge has come here with the link back from the page of their verdicts (which says so in the state
     * of the navigation), and not by opening or reloading the page.
     */
    static resumed(): boolean {
        try {
            return window.history.state?.resumed === true;
        } catch (e) {
            return false;
        }
    }

    ngAfterViewInit(): void {
        this.zone.runOutsideAngular(() => {
            JudgementViewerComponent.ACTIVITY_EVENTS.forEach((type) => document.addEventListener(type, this.onActivity, { capture: true, passive: true }));
        });
        if (JudgementViewerComponent.resumed()) {
            /* The judge comes back from the page of their verdicts: they have read the introduction already. */
            setTimeout(() => {
                this.init();
                this.initialiseDeadMansSwitch();
            });
            return;
        }
        const dialogRef = this.dialog.open(JudgementDialogComponent, {
            width: '400px',
            data: {
                title: 'Judgement Intro',
                body:
                    '<h3>Hello Judge</h3>\n' +
                    '    <p>\n' +
                    '        Once you clicked any of the button below, the judging view will open.\n' +
                    '        Your task will be to judge, whether the shown video segment fulfills the given description or not.\n' +
                    '        In case of doubt, you also can opt for <i>don\'t know</i>.\n' +
                    '    </p>\n' +
                    '    <p>\n' +
                    '        <b>Information:</b>\n' +
                    '        Red border means this is for context only: You shall not judge what is in a red border.\n' +
                    '        The colour change indicates a new task, hence a new description. Read it before you make a verdict.\n' +
                    '    </p>' +
                    '    <p>\n' +
                    '        Thank you for being a fair Judge!\n' +
                    '    </p>',
            } as JudgementDialogContent,
        });
        dialogRef.afterClosed().subscribe((_) => {
            this.init();
            this.initialiseDeadMansSwitch();
        });
    }

    @HostListener('document:keypress', ['$event'])
    handleKeyboardEvent(event: KeyboardEvent) {
        /* A key that is held down repeats; shortcuts of the browser (e.g., Ctrl+R) are not verdicts. */
        if (event.repeat || event.ctrlKey || event.metaKey || event.altKey) {
            return;
        }
        /* While a dialog is open (e.g., the queue), the submission behind it is not judged by the keyboard. */
        if (this.isDialogOpen()) {
            return;
        }
        /* r = right or y = yes, w = wrong or n = no, u = unclear. There are no other keys for a verdict. */
        switch (event.key?.toLowerCase()) {
            case 'r':
            case 'y':
                this.judge('CORRECT');
                break;
            case 'u':
                this.judge('UNDECIDABLE');
                break;
            case 'w':
            case 'n':
                this.judge('WRONG');
                break;
        }
    }

    @HostListener('document:keydown', ['$event'])
    handleKeydown(event: KeyboardEvent) {
        if (event.code === 'Space' && this.judgePlayer && !this.isDialogOpen()) {
            event.preventDefault();
            this.judgePlayer.togglePlaying();
        }
    }

    init(): void {
        /* Subscription and current run id */
        this.runId = this.activeRoute.params.pipe(map((p) => p.runId));
        /* Poll for score status in a given interval */
        this.statusSub = interval(this.pollingFrequency)
            .pipe(
                withLatestFrom(this.runId),
                /* exhaustMap: a response that takes longer than the polling interval is waited for and not cancelled. */
                exhaustMap(([i, runId]) => {
                    return this.judgementService.getApiV2EvaluationByEvaluationIdJudgeStatus(runId).pipe(
                        catchError((err) => {
                            console.log('Error in JudgeStatus');
                            console.log(err);
                            return of(null);
                        }),
                        filter((x) => x !== null)
                    );
                }),
                filter((x) => x != null)
            )
            .subscribe((value) => {
                let pending = 0;
                let open = 0;
                value.forEach((j) => {
                    pending += j.pending;
                    open += j.open;
                });
                this.updateProgress(pending, open);
            });

        /* Poll for the verdicts of the other judges. */
        this.activitySub = interval(JudgementViewerComponent.ACTIVITY_INTERVAL)
            .pipe(
                withLatestFrom(this.runId),
                exhaustMap(([i, runId]) => this.judgementService.getApiV2EvaluationByEvaluationIdJudgeActivity(runId).pipe(catchError(() => of(null as ApiJudgementActivity[]))))
            )
            .subscribe((events) => this.showActivity(events));

        /* Poll for the next submission in a given interval. */
        this.requestSub = interval(this.pollingFrequency)
            .pipe(
                withLatestFrom(this.runId),
                /*
                 * exhaustMap: the server hands a submission out with its response. A response that takes longer than
                 * the polling interval must not be cancelled, or that submission would be lost for this judge and
                 * blocked for all others until its reservation times out.
                 */
                exhaustMap(([i, runId]) => {
                    /* Stop polling while judgment is ongooing */
                    if (this.runId && !this.isJudgmentAvailable) {
                        return this.judgementService.getApiV2EvaluationByEvaluationIdJudgeNext(runId, 'response').pipe(
                            map((req: HttpResponse<ApiJudgementRequest>) => {
                                if (req.status === 202) {
                                    this.noJudgementMessage = 'There is currently no submission awaiting judgement.';
                                    /* Don't penalise if there's nothing to do*/
                                    this.deadMansSwitchTime = 0;
                                    return null;
                                } else {
                                    return req.body;
                                }
                            }),
                            catchError((err) => {
                                const httperr = err as HttpErrorResponse;
                                if (httperr && httperr.status === 404) {
                                    this.router.navigate(['/evaluation/list']);
                                    return of(null);
                                }
                                console.log('[Judgem.View] Error in getJudgeNext: ');
                                console.log(err);
                                return of(null);
                            })
                        );
                    } else {
                        return of(null);
                    }
                }),
                filter((x) => x != null)
            )
            .subscribe((req) => {
                console.log('[Judgem.View] Received request');
                console.log(req);
                if (this.isJudgmentAvailable) {
                    /* The judge has gone back to the previous submission in the meantime: this one is shown afterwards. */
                    this.interruptedRequest = req;
                    this.lastKeepAlive = Date.now();
                } else {
                    this.show(req);
                }
            });
    }

    /** True, while a dialog is open on top of the judgement view. */
    private isDialogOpen(): boolean {
        return (this.dialog.openDialogs?.length ?? 0) > 0;
    }

    trackActivity(index: number, line: JudgeActivityLine) {
        return line.id;
    }

    /**
     * Puts the verdicts of the other judges that have not been shown yet on display.
     *
     * @param events The most recent verdicts as listed by the server, oldest first; null if the request has failed.
     */
    private showActivity(events: ApiJudgementActivity[] | null) {
        const now = Date.now();
        let lines = this.activityLines.filter((line) => line.expires > now);
        if (events != null && events.length > 0) {
            /* Numbers below the last one seen: another evaluation, or the clock of the server was set back. Start anew. */
            if (this.lastActivityId !== null && events[events.length - 1].id < this.lastActivityId) {
                this.lastActivityId = null;
            }
            for (const event of events) {
                if (this.lastActivityId !== null && event.id <= this.lastActivityId) {
                    continue;
                }
                this.lastActivityId = event.id;
                /* Not the own verdicts, and nothing from before this view was opened (or from a longer pause). */
                if (event.own || event.age >= JudgementViewerComponent.ACTIVITY_MAX_AGE) {
                    continue;
                }
                const life = JudgementViewerComponent.ACTIVITY_DISPLAY_TIME;
                lines.push({
                    id: event.id,
                    text: JudgementViewerComponent.describe(event),
                    verdict: event.verdict,
                    expires: now + life,
                    fadeAfter: Math.max(0, life - JudgementViewerComponent.ACTIVITY_FADE_TIME)
                });
            }
        }
        if (lines.length > JudgementViewerComponent.ACTIVITY_LINES) {
            lines = lines.slice(lines.length - JudgementViewerComponent.ACTIVITY_LINES);
        }
        this.activityLines = lines;
    }

    /** A verdict of a judge as a short line, e.g. "judge1 rated submission by team7 as Correct". */
    private static describe(event: ApiJudgementActivity): string {
        const verdict = event.verdict === 'CORRECT' ? 'Correct' : event.verdict === 'WRONG' ? 'Wrong' : 'Unclear';
        const judge = event.judge ?? 'A judge';
        const users = event.users ?? [];
        const names = users.length > 3 ? `${users.slice(0, 3).join(', ')} +${users.length - 3} more` : users.join(', ');
        const submission = users.length === 0 ? 'a submission' : `submission${users.length > 1 ? 's' : ''} by ${names}`;
        const automatic = event.automatic > 0 ? ` (+${event.automatic} overlapping)` : '';
        return event.revised
            ? `${judge} changed verdict for ${submission} to ${verdict}`
            : `${judge} rated ${submission} as ${verdict}${automatic}`;
    }

    allAnswers(){
        return this.observableJudgementRequest?.value?.answerSet?.answers || []
    }

    /**
     *
     */
    ngOnDestroy(): void {
        JudgementViewerComponent.ACTIVITY_EVENTS.forEach((type) => document.removeEventListener(type, this.onActivity, { capture: true }));
        this.ownSubscription?.unsubscribe();
        this.ownSubscription = null;
        this.endFlash();
        Array.from(this.alsoSettledTimers.keys()).forEach((id) => this.forgetNote(id));
        this.alsoSettledNotes = [];
        this.stopAll();
    }

    public updateProgress(pending: number, open: number) {
        this.openSubmissions.next(Math.round(open));
        this.pendingSubmissions.next(Math.round(pending));
    }

    /**
     * The verdict the judge has just given, while the page shows it; empty otherwise. It is a list so that a verdict
     * that follows at once is shown from its beginning: every verdict gets an element of its own.
     */
    verdictFlashes: { id: number; verdict: ApiVerdictStatus; label: string; symbol: string }[] = [];

    private flashTimer: ReturnType<typeof setTimeout> | null = null;
    private flashCount = 0;

    trackFlash(index: number, flash: { id: number }): number {
        return flash.id;
    }

    /** Shows for a moment which verdict the judge has given. */
    private flash(verdict: ApiVerdictStatus) {
        const how = JudgementViewerComponent.FLASHES[verdict];
        if (how == null) {
            return;
        }
        this.endFlash();
        this.verdictFlashes = [{ id: ++this.flashCount, verdict, label: how.label, symbol: how.symbol }];
        this.flashTimer = setTimeout(() => {
            this.flashTimer = null;
            this.verdictFlashes = [];
        }, JudgementViewerComponent.FLASH_TIME);
    }

    private endFlash() {
        if (this.flashTimer != null) {
            clearTimeout(this.flashTimer);
            this.flashTimer = null;
        }
        this.verdictFlashes = [];
    }

    /**
     * For this long the judge is told that a verdict has settled other submissions in the queue as well (milliseconds).
     */
    static readonly ALSO_SETTLED_TIME = 6000;

    /** At most this many such notes are on display; an older one makes room. */
    private static readonly ALSO_SETTLED_NOTES = 3;

    /** The notes about other submissions that a verdict of this judge has settled, while they are on display. */
    alsoSettledNotes: { id: number; total: number; text: string }[] = [];

    private alsoSettledTimers = new Map<number, ReturnType<typeof setTimeout>>();
    private alsoSettledCount = 0;

    trackNote(index: number, note: { id: number }): number {
        return note.id;
    }

    /**
     * What a verdict has done to submissions in the queue other than the one the judge has seen, in words; null if
     * it has done nothing.
     *
     * @param same How many have received the same verdict: submissions of the same segment or, with automatic rating
     * by overlap, of a segment that overlaps enough.
     * @param ignored How many a rule ignores now (a correct submission of the user for the same video, or the limit
     * of submissions per user).
     */
    static alsoSettled(same: number | null | undefined, ignored: number | null | undefined, returned?: number | null): string | null {
        const rated = Math.max(0, Math.round(same ?? 0)) || 0;
        const dropped = Math.max(0, Math.round(ignored ?? 0)) || 0;
        const back = Math.max(0, Math.round(returned ?? 0)) || 0;
        const total = rated + dropped + back;
        if (total === 0) {
            return null;
        }
        const parts: string[] = [];
        if (rated > 0) {
            parts.push(`${rated} got the same verdict`);
        }
        if (dropped > 0) {
            parts.push(`${dropped} ${dropped === 1 ? 'is' : 'are'} ignored now by a rule`);
        }
        if (back > 0) {
            /* Only a changed verdict does that: what a rule had ignored because of the old verdict is to be judged after all. */
            parts.push(`${back} ${back === 1 ? 'is' : 'are'} back in the queue`);
        }
        return `Your verdict also ${rated + dropped > 0 ? 'settled' : 'affected'} ${total} other submission${total === 1 ? '' : 's'} in the queue: ${parts.join(', ')}.`;
    }

    /** Tells the judge for a moment that the verdict has settled other submissions in the queue, if it has. */
    private tellAlsoSettled(same: number | null | undefined, ignored: number | null | undefined, returned?: number | null) {
        const text = JudgementViewerComponent.alsoSettled(same, ignored, returned);
        if (text == null) {
            return;
        }
        const id = ++this.alsoSettledCount;
        const total = Math.round(same ?? 0) + Math.round(ignored ?? 0) + Math.round(returned ?? 0);
        const notes = [...this.alsoSettledNotes, { id, total, text }];
        while (notes.length > JudgementViewerComponent.ALSO_SETTLED_NOTES) {
            this.forgetNote(notes.shift().id);
        }
        this.alsoSettledNotes = notes;
        this.alsoSettledTimers.set(id, setTimeout(() => {
            this.alsoSettledTimers.delete(id);
            this.alsoSettledNotes = this.alsoSettledNotes.filter((note) => note.id !== id);
        }, JudgementViewerComponent.ALSO_SETTLED_TIME));
    }

    private forgetNote(id: number) {
        const timer = this.alsoSettledTimers.get(id);
        if (timer != null) {
            clearTimeout(timer);
            this.alsoSettledTimers.delete(id);
        }
    }

    public judge(status: ApiVerdictStatus) {
        if (!this.isJudgmentAvailable || !this.judgementRequest) {
            return; /* Nothing to judge, e.g., a shortcut key pressed while waiting for a submission. */
        }
        if (Date.now() - this.shownAt < JudgementViewerComponent.MIN_VIEW_TIME) {
            return; /* A double click or a held key: the judge cannot have seen this submission yet. */
        }
        this.deadMansSwitchTime = 0;
        /* The judge sees at once what they have rated: with the keys, there is no button under the mouse pointer to tell. */
        this.flash(status);
        const request = this.judgementRequest;
        /* A verdict that changes the previous one is not one more verdict of this judge. */
        const first = !this.revising;
        const judgement = {
            token: request.token,
            validator: request.validator,
            verdict: status,
        } as ApiJudgement;
        /* The judge can go back to this submission and change the verdict, unless the server does not take the verdict. */
        this.previousJudgementRequest = request;
        this.runId
            .pipe(take(1), switchMap((runId) => this.judgementService.postApiV2EvaluationByEvaluationIdJudge(runId, judgement)),
                catchError((err) => {
                    const httperr = err as HttpErrorResponse;
                    if (httperr && (httperr.status === 408 || httperr.status === 409)) {
                        /* 409 has two reasons; the server says which one. */
                        const reason: string = httperr.error?.description ?? '';
                        this.snackBar.open(
                            httperr.status === 409
                                ? (reason.includes('moved on') ? reason : `The verdict was not needed anymore: an administrator has rated this submission in the meantime.`)
                                : `The verdict was not accepted by the server: the submission had already gone back to the queue.`,
                            null, {duration: 5000, verticalPosition: 'top'});
                        /* There is no verdict of this judge that could be changed. */
                        if (this.previousJudgementRequest === request) {
                            this.previousJudgementRequest = null;
                        }
                        return of(null);
                    }
                    console.log('[Judgem.View] Error in judge: ');
                    console.log(err);
                    return of(null);
                }))
            .subscribe((res) => {
                if (res) {
                    /* At the top, so that the message does not lie on the verdict buttons. */
                    this.snackBar.open(res.description, null, {duration: 3000, verticalPosition: 'top'});
                    /* The verdict may have settled other submissions in the queue as well: the judge is told how many. */
                    this.tellAlsoSettled(res.same, res.ignored, res.returned);
                    /* One more verdict of this judge for the task, to be found on the page of their verdicts. */
                    if (first) {
                        this.ownVerdicts = this.ownValidator === request.validator ? this.ownVerdicts + 1 : 1;
                        this.ownValidator = request.validator;
                    }
                }
            });
        this.continueAfterRevision();
    }

    /** Shows the submission that was judged last again, so that the judge can change the verdict. */
    goBack() {
        if (!this.previousJudgementRequest || this.revising) {
            return;
        }
        const previous = this.previousJudgementRequest;
        this.previousJudgementRequest = null;
        /* The submission on display, if any, stays reserved for this judge and is shown again afterwards. */
        this.interruptedRequest = this.isJudgmentAvailable ? this.judgementRequest : null;
        this.deadMansSwitchTime = 0;
        this.show(previous, true);
    }

    /** Leaves the verdict for the previous submission as it is. */
    cancelRevision() {
        if (!this.revising) {
            return;
        }
        this.previousJudgementRequest = this.judgementRequest;
        this.continueAfterRevision();
    }

    /** Shows the given submission to the judge. */
    private show(req: ApiJudgementRequest, revising = false) {
        if (this.prevDescHash) {
            this.isNewJudgementDesc = this.prevDescHash !== this.hashCode(req.taskDescription);
            console.log('new: ' + this.isNewJudgementDesc);
            if (this.isNewJudgementDesc) {
                this.status = 'fresh';
                window.scroll(0,0);
            } else {
                this.status = 'known';
            }
        }
        this.revising = revising;
        this.judgementRequest = req;
        this.observableJudgementRequest.next(req);
        this.isJudgmentAvailable = true;
        this.prevDescHash = this.hashCode(req.taskDescription);
        this.shownAt = Date.now();
        if (!revising && req !== this.interruptedRequest) {
            this.lastKeepAlive = Date.now(); /* The server has just handed it out. */
        }
    }

    /** Removes the submission on display; the next one is then polled for. */
    private clear() {
        this.judgementRequest = null;
        this.isJudgmentAvailable = false;
        this.revising = false;
        this.observableJudgementRequest.next(null);
    }

    /** After a verdict: returns to the submission the judge had interrupted to change the previous verdict, if any. */
    private continueAfterRevision() {
        const interrupted = this.interruptedRequest;
        if (interrupted) {
            this.show(interrupted);
            this.interruptedRequest = null;
        } else {
            this.clear();
        }
    }

    private stopAll() {
        this.requestSub?.unsubscribe();
        this.requestSub = null;
        this.statusSub?.unsubscribe();
        this.statusSub = null;
        this.activitySub?.unsubscribe();
        this.activitySub = null;
        this.activityLines = [];
        this.deadMansSwitchSub?.unsubscribe();
        this.deadMansSwitchSub = null;
        if (this.judgePlayer) {
            this.judgePlayer.stop();
        }
    }

    private initialiseDeadMansSwitch() {
        /* Dead Man's Switch: Timeout upon no action */
        this.deadMansSwitchSub = timer(1000, 1000).subscribe((val) => {
            /* emits the second value every second, with a single second delay in the beginning */
            this.deadMansSwitchTime++;
            this.keepAlive();
            /* If there's a timeout, display the reactivate dialog */
            if (this.deadMansSwitchTime >= this.timeout) {
                /* No more polling */
                this.stopAll();
                /* Reset time, to be safe */
                this.deadMansSwitchTime = 0;
                /*
                 * The submissions this judge holds go back to the queue on the server. They must not stay on
                 * display: a verdict for them would no longer be accepted.
                 */
                this.interruptedRequest = null;
                this.clear();
                /* Show the dialog */
                const ref = this.dialog.open(JudgementDialogComponent, {
                    width: '400px',
                    data: {
                        title: 'Judgement Inactive',
                        body:
                            '<h3>Judgement Deactivated</h3>\n' +
                            '<p>Judgement was deactivated, because there was no input for ' + this.timeout + ' seconds. ' +
                            'The submission you were looking at has gone back to the queue.</p>\n' +
                            '<p>You can continue judging by closing this dialog.</p>',
                    } as JudgementDialogContent,
                });
                ref.afterClosed().subscribe((_) => {
                    /* Apparently, the judge is back, so restart everything */
                    this.deadMansSwitchTime = 0;
                    this.init();
                    this.initialiseDeadMansSwitch();
                });
            }
        });
    }

    /**
     * Keeps in touch with the server about the submissions that are reserved for this judge.
     *
     * If there was input of the judge since the last time and the last time is long enough ago, the server is told
     * that the judge is still working on them, which extends the reservation. In between, the server is only asked
     * whether they are still reserved: an administrator may have rated a submission in the meantime.
     */
    private keepAlive() {
        const held: ApiJudgementRequest[] = [];
        if (this.isJudgmentAvailable && this.judgementRequest && !this.revising) {
            held.push(this.judgementRequest);
        }
        if (this.interruptedRequest) {
            held.push(this.interruptedRequest);
        }
        if (held.length === 0) {
            return;
        }
        const now = Date.now();
        const extend = this.activity && now - this.lastKeepAlive >= JudgementViewerComponent.KEEP_ALIVE_INTERVAL;
        if (!extend) {
            /* Only asking: not too often, and not when judging is about to be paused anyway. */
            if (now - Math.max(this.lastReservationCheck, this.lastKeepAlive) < JudgementViewerComponent.RESERVATION_CHECK_INTERVAL
                || this.deadMansSwitchTime >= this.timeout - 5) {
                return;
            }
        } else {
            this.activity = false;
            this.lastKeepAlive = now;
        }
        this.lastReservationCheck = now;
        held.forEach((request) => {
            this.runId
                .pipe(take(1), switchMap((runId) => this.judgementService.postApiV2EvaluationByEvaluationIdJudgeAlive(runId, { token: request.token, validator: request.validator, extend })))
                .subscribe({
                    next: () => {},
                    error: (err) => {
                        const status = (err as HttpErrorResponse)?.status;
                        if (status === 408) {
                            this.released(request);
                        } else if (status === 409) {
                            this.released(request, true);
                        }
                    }
                });
        });
    }

    /**
     * The server no longer reserves the given submission for this judge.
     *
     * @param request The submission.
     * @param rated True, if an administrator has rated it; otherwise, it has gone back to the queue.
     */
    private released(request: ApiJudgementRequest, rated = false) {
        if (this.interruptedRequest === request) {
            this.interruptedRequest = null;
        } else if (this.judgementRequest === request && !this.revising) {
            this.snackBar.open(
                rated
                    ? `An administrator has rated this submission in the meantime.`
                    : `This submission has gone back to the queue. You will see it again, unless another judge takes it.`,
                null, {duration: 5000, verticalPosition: 'top'});
            this.clear();
        }
    }

    /**
     * Kindly provided by https://stackoverflow.com/a/7616484
     */
    private hashCode(str: string) {
        let hash = 0;
        let i;
        let chr;
        for (i = 0; i < str.length; i++) {
            chr = str.charCodeAt(i);
            // eslint-disable-next-line no-bitwise
            hash = (hash << 5) - hash + chr;
            // eslint-disable-next-line no-bitwise
            hash |= 0; // Convert to 32bit integer
        }
        return hash as number;
    }
}
