import { AfterViewChecked, Component, ElementRef, Input, OnDestroy, OnInit, ViewChild } from "@angular/core";
import { BehaviorSubject, Observable, Subscription } from 'rxjs';
import { AppConfig } from '../app.config';
import { ApiAnswerType, ApiJudgementRequest } from "../../../openapi";
import { JudgementPlayer, JudgementSegment, JudgementSegments } from './judgement-player';

@Component({
    selector: 'app-judgement-media-viewer',
    templateUrl: './judgement-media-viewer.component.html',
    styleUrls: ['./judgement-media-viewer.component.scss'],
    standalone: false
})
export class JudgementMediaViewerComponent implements OnInit, OnDestroy, AfterViewChecked {

  /**
   * The zero-based index in the answerset to which this viewer is for
   */
  @Input() answerIndex = 0;
  /**
   * The observable holding the currently judged request (i.e. the submission to judge)
   */
  @Input() req: Observable<ApiJudgementRequest>;
  /**
   * Padding to add, if the submission is too short
   * Will be added to the start and end, i.e. the actual played length will be
   * submission.duration + 2 * padding.
   * Default= 3s
   */
  @Input() padding = 3;
  /**
   * Too short submission duration threshold (if shorten than this, the padding is added).
   * Default: 3s
   */
  @Input() tooShortThreshold = 10;
  @ViewChild('videoPlayer', { static: false }) video: ElementRef;

  mediaUrl: Observable<string>;
  videoUrlDebug: Observable<string>;
  /** Position within the played segment in percent. */
  playtime = 0;
  /** True, while the video shows temporal context and not the submitted segment. */
  inTemporalContext = false;
  /** Set, if the video cannot be played. */
  playbackError: string = null;
  activeType: BehaviorSubject<ApiAnswerType> = new BehaviorSubject<ApiAnswerType>(null);
  /** Current text to display. */
  currentText: Observable<string>;
  /** Font size in em. TODO: Make configurable. */
  fontSize = 2.5;

  hasTemporalPadding = false;

  private requestSub: Subscription;
  /** The request that is on display. */
  private request: ApiJudgementRequest = null;
  /** The player of the video on display, the segment it plays and the URL of the video. */
  private player: JudgementPlayer = null;
  private segment: JudgementSegment = null;
  private playerUrl: string = null;
  /** True, if a video is to be played as soon as the video element exists. */
  private playerPending = false;

  constructor(public config: AppConfig) {}

  private static log(msg: string) {
    console.log(`[JudgeMedia] ${msg}`);
  }

  ngOnInit(): void {
    /* Handling request */
    this.requestSub = this.req.subscribe((req) => {
      if (req != null) {
        this.show(req);
      } else {
        this.stop();
      }
    });
  }

  /** Stops playback, releases the video and shows nothing. */
  stop() {
    this.releasePlayer();
    this.request = null;
    this.mediaUrl = undefined;
    this.videoUrlDebug = undefined;
    this.currentText = undefined;
    this.playbackError = null;
    if (this.activeType.value != null) {
      this.activeType.next(undefined);
    }
  }

  ngOnDestroy(): void {
    this.stop();
    this.requestSub?.unsubscribe();
  }

  togglePlaying() {
    this.player?.togglePlaying();
  }

  seekToPosition(event: MouseEvent) {
    const element = event.currentTarget as HTMLElement;
    if (this.player && element && element.clientWidth > 0) {
      this.player.seekTo(event.offsetX / element.clientWidth);
    }
  }

  play() {
    this.player?.resume();
  }

  onTemporalContextToggle(event) {
    /* Play the same submission again, with or without temporal context. */
    if (this.request != null) {
      this.show(this.request);
    }
  }

  ngAfterViewChecked(): void {
    this.attachPlayer();
  }

  /** Shows the answer of the given request this viewer is for. */
  private show(req: ApiJudgementRequest) {
    this.releasePlayer();
    this.request = req;
    this.playbackError = null;
    const type = req?.answerSet?.answers[this.answerIndex]?.type;
    if (this.activeType.value !== type) {
      this.activeType.next(type);
    }
    switch (type) {
      case "ITEM":
        this.initItem(req);
        break;
      case "TEMPORAL":
        this.initSegment(req);
        break;
      case "TEXT":
        this.initText(req);
        break;
    }
  }

  private initSegment(req: ApiJudgementRequest) {
    const answer = req.answerSet.answers[this.answerIndex];
    this.segment = JudgementSegments.of(answer.start, answer.end, this.hasTemporalPadding, this.padding, this.tooShortThreshold);
    this.playerUrl = this.config.resolveApiUrl(`/media/${answer.item.mediaItemId}`);
    const url = `${this.playerUrl}#t=${this.segment.start},${this.segment.end}`;
    this.mediaUrl = new Observable<string>((sub) => sub.next(url));
    this.videoUrlDebug = new Observable<string>((sub) => sub.next(url)); // TODO Debug only
    this.playerPending = true;
    this.attachPlayer();
    JudgementMediaViewerComponent.log(`Handled request: src=${this.playerUrl}, start=${this.segment.start}, end=${this.segment.end}`);
  }

  private initItem(req: ApiJudgementRequest) {
    const url = this.config.resolveApiUrl(`/media/${req.answerSet.answers[this.answerIndex].item.mediaItemId}`);
    this.mediaUrl = new Observable<string>((sub) => sub.next(url));
    this.videoUrlDebug = new Observable<string>((sub) => sub.next(url)); // TODO Debug only
  }

  private initText(req: ApiJudgementRequest) {
    this.currentText = new Observable<string>((sub) => sub.next(req.answerSet.answers[this.answerIndex].text));
  }

  /**
   * Starts to play the pending segment, once the video element exists. The element is created by the template
   * after the request has arrived, hence this is tried again after every change detection.
   */
  private attachPlayer() {
    const element = this.video?.nativeElement as HTMLVideoElement;
    if (!this.playerPending || !element) {
      return;
    }
    this.playerPending = false;
    this.playtime = 0;
    this.inTemporalContext = false;
    this.player = new JudgementPlayer(
      element,
      this.playerUrl,
      this.segment,
      (percent, context) => {
        this.playtime = percent;
        this.inTemporalContext = context;
      },
      (message) => {
        this.playbackError = message;
      }
    );
  }

  private releasePlayer() {
    this.playerPending = false;
    this.player?.destroy();
    this.player = null;
    this.playtime = 0;
    this.inTemporalContext = false;
  }
}
