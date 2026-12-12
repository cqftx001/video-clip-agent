package com.videoagent.clip;

import com.videoagent.jobs.Jobs;
import com.videoagent.jobs.JobPools;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.AppProperties;
import com.videoagent.analysis.AnalysisDto.OffTopicDto;
import com.videoagent.analysis.AnalysisStatus;
import com.videoagent.analysis.Claim;
import com.videoagent.analysis.ClaimRepository;
import com.videoagent.analysis.EvidenceRange;
import com.videoagent.analysis.VideoAnalysis;
import com.videoagent.analysis.VideoAnalysisRepository;
import com.videoagent.clip.ClipDto.PieceDto;
import com.videoagent.media.MediaTools;
import com.videoagent.transcript.TranscriptSegment;
import com.videoagent.transcript.TranscriptSegmentRepository;
import com.videoagent.video.VideoAsset;
import com.videoagent.video.VideoAssetRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * Background clip job. Steps:
 *  1. score  – the LLM scores whole-sentence lines 1–3 (IDs only), using the transcript + claims + off-topic parts;
 *  2. pick   – ClipPlanValidator checks the IDs and picks the highest-scoring lines that fit the target (knapsack);
 *  3. snap   – move every cut into a pause (ffmpeg silencedetect), outward first, so no word is cut in half;
 *  4. render – one ffmpeg call: trim each piece, concat them, re-encode;
 *  5. subs   – shift the kept sentences to the new timeline and write .srt / .vtt.
 */
@Component
public class ClipProcessor {

    private static final Logger log = LoggerFactory.getLogger(ClipProcessor.class);
    /** A piece shorter than this after snapping is dropped (it would be a blip). */
    static final long MIN_PIECE_MS = 300;

    private final ClipJobRepository jobRepository;
    private final VideoAssetRepository videoRepository;
    private final TranscriptSegmentRepository segmentRepository;
    private final VideoAnalysisRepository analysisRepository;
    private final ClaimRepository claimRepository;
    private final ClipPlanner planner;
    private final MediaTools mediaTools;
    private final Jobs jobs;
    private final ObjectMapper mapper;
    private final AppProperties.Clip settings;
    private final Path clipsRoot;

    public ClipProcessor(ClipJobRepository jobRepository, VideoAssetRepository videoRepository,
                         TranscriptSegmentRepository segmentRepository, VideoAnalysisRepository analysisRepository,
                         ClaimRepository claimRepository, ClipPlanner planner, MediaTools mediaTools,
                         ObjectMapper mapper, AppProperties props, Jobs jobs) {
        this.jobRepository = jobRepository;
        this.videoRepository = videoRepository;
        this.segmentRepository = segmentRepository;
        this.analysisRepository = analysisRepository;
        this.claimRepository = claimRepository;
        this.planner = planner;
        this.mediaTools = mediaTools;
        this.jobs = jobs;
        this.mapper = mapper;
        this.settings = props.clip();
        this.clipsRoot = clipsRoot(props);
    }

    /** Clip 3 is written to {storage}/clips/3.mp4, 3.srt, 3.vtt. */
    static Path clipsRoot(AppProperties props) {
        return Path.of(props.storageDir()).toAbsolutePath().resolve("clips");
    }

    @Async(JobPools.MEDIA)
    public void run(Long jobId) {
        ClipJob job = jobRepository.findById(jobId).orElse(null);
        if (job == null) return;
        try {
            job.countAttempt();
            jobRepository.save(job);
            VideoAsset video = videoRepository.findById(job.getVideoId()).orElseThrow();
            Path source = Path.of(video.getFilePath());
            List<TranscriptSegment> segments = segmentRepository.findByVideoIdOrderBySeq(video.getId());
            VideoAnalysis analysis = analysisRepository
                    .findFirstByVideoIdAndStatusOrderByIdDesc(video.getId(), AnalysisStatus.DONE).orElse(null);
            List<Claim> claims = analysis == null ? List.of() : claimRepository.findByAnalysisIdOrderBySeq(analysis.getId());
            List<OffTopicDto> offTopic = analysis == null || analysis.getOffTopicJson() == null ? List.of()
                    : mapper.readValue(analysis.getOffTopicJson(), new TypeReference<>() { });

            // 1 + 2: the model scores lines, the program picks what fits (knapsack).
            String prompt = buildPrompt(video.getTitle(), segments, claims, offTopic, job.getTargetMs(), job.getGoal());
            long t0 = System.currentTimeMillis();
            ClipDraft draft = planner.plan(prompt);
            log.info("clip {} scores: {}", jobId, draft == null ? null : draft.picks());
            ClipPlanValidator.Result plan = ClipPlanValidator.validate(draft, segments, job.getTargetMs(),
                    keysIn(segments, claims.stream().flatMap(c -> c.getEvidence().stream())
                            .filter(e -> e.getVisualKey() == null).map(e -> new String[] {e.getFromKey(), e.getToKey()}).toList()),
                    keysIn(segments, offTopic.stream().map(o -> new String[] {o.from(), o.to()}).toList()));
            long llmMillis = System.currentTimeMillis() - t0;
            if (plan.pieces().isEmpty()) {
                throw new IllegalStateException("Nothing to keep: " + String.join("; ", plan.problems()));
            }

            // 3: snap cuts into pauses.
            long t1 = System.currentTimeMillis();
            List<long[]> silences = findPauses(source);
            long duration = video.getDurationMs() == null ? Long.MAX_VALUE : video.getDurationMs();
            List<PieceDto> pieces = snapPieces(plan.pieces(), silences, settings.snapOutwardMs(), settings.snapInwardMs(), duration);
            if (pieces.isEmpty()) throw new IllegalStateException("All pieces were too short after snapping.");
            long total = pieces.stream().mapToLong(p -> p.cutEndMs() - p.cutStartMs()).sum();
            String warning = plan.problems().isEmpty() ? null : String.join("；", plan.problems());
            job.recordPlan(analysis == null ? null : analysis.getId(), mapper.writeValueAsString(pieces), total,
                    warning, llmMillis);
            jobRepository.save(job);

            // 4 + 5: render and write subtitles.
            Files.createDirectories(clipsRoot);
            List<long[]> cuts = pieces.stream().map(p -> new long[] {p.cutStartMs(), p.cutEndMs()}).toList();
            mediaTools.renderClip(source, cuts, mediaTools.hasAudio(source), clipsRoot.resolve(jobId + ".mp4"));
            List<ClipTimeline.Cue> cues = ClipTimeline.subtitles(
                    pieces.stream().map(p -> new ClipTimeline.Cut(p.cutStartMs(), p.cutEndMs())).toList(), segments);
            Files.writeString(clipsRoot.resolve(jobId + ".srt"), ClipTimeline.toSrt(cues), StandardCharsets.UTF_8);
            Files.writeString(clipsRoot.resolve(jobId + ".vtt"), ClipTimeline.toVtt(cues), StandardCharsets.UTF_8);

            job.markDone(System.currentTimeMillis() - t1);
            jobRepository.save(job);
            log.info("clip {} of video {} done: {} pieces, {} ms (target {} ms), llm {} ms",
                    jobId, video.getId(), pieces.size(), total, job.getTargetMs(), llmMillis);
        } catch (Exception e) {
            if (jobs.stopping()) {
                log.info("clip {} interrupted by shutdown, resumes at the next start", jobId);
                return;
            }
            log.error("clip {} failed", jobId, e);
            job.markFailed(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            jobRepository.save(job);
        }
    }

    /**
     * Pauses from ffmpeg silencedetect, plus VAD pauses when the tool is configured. Both, not one or the other:
     * VAD finds pauses under background music, but it pads speech and merged a 0.23 s pause in clean speech that
     * silencedetect found (real retest: a clip that had 2/2 cuts in pauses dropped to 0/2 with VAD alone).
     */
    private List<long[]> findPauses(Path source) throws java.io.IOException {
        List<long[]> pauses = new ArrayList<>(
                mediaTools.detectSilences(source, settings.silenceNoise(), settings.silenceMinSeconds()));
        String cmd = settings.vadCommand();
        String model = settings.vadModel();
        if (cmd != null && !cmd.isBlank() && model != null && Files.exists(Path.of(model))) {
            try {
                pauses.addAll(mediaTools.detectPausesByVad(source, cmd, model, settings.silenceMinSeconds()));
            } catch (Exception e) {
                log.warn("VAD failed ({}), using silencedetect only", e.getMessage());
            }
        }
        return pauses;
    }

    /**
     * Moves each piece's start and end into the nearest pause, keeps it inside the video, and makes sure
     * a snapped start never goes back into the previous piece. Also records where each piece starts in the clip.
     */
    static List<PieceDto> snapPieces(List<ClipPlanValidator.Piece> pieces, List<long[]> silences, long outwardMs,
                                     long inwardMs, long durationMs) {
        List<PieceDto> out = new ArrayList<>();
        long previousEnd = 0;
        long clipTime = 0;
        for (ClipPlanValidator.Piece p : pieces) {
            // Inward snapping may eat at most 1/4 of the piece at each end. Real test: a 2.46 s line had a
            // pause 0.5 s in from its start and 1.3 s in from its end, both ends moved in, 0.61 s was left.
            long inward = Math.min(inwardMs, (p.endMs() - p.startMs()) / 4);
            long start = Math.max(previousEnd, Math.max(0, CutSnapper.snap(p.startMs(), silences, outwardMs, inward, true)));
            long end = Math.min(durationMs, CutSnapper.snap(p.endMs(), silences, outwardMs, inward, false));
            if (end - start < MIN_PIECE_MS) continue;
            out.add(new PieceDto(p.fromKey(), p.toKey(), p.startMs(), p.endMs(), start, end, clipTime, p.reason(),
                    CutSnapper.inPause(start, silences), CutSnapper.inPause(end, silences)));
            clipTime += end - start;
            previousEnd = end;
        }
        return out;
    }

    /**
     * The user message for the planner. Each line carries the sentence's length, so the model can add
     * up durations itself (we still check the sum in code).
     */
    static String buildPrompt(String title, List<TranscriptSegment> segments, List<Claim> claims,
                              List<OffTopicDto> offTopic, long targetMs, String goal) {
        StringBuilder sb = new StringBuilder();
        sb.append("视频标题：").append(title).append('\n');
        sb.append("剪辑目标：剪成不超过 ").append(targetMs / 1000).append(" 秒的精华版（程序按你的打分挑选，你不用算总时长）");
        if (goal != null && !goal.isBlank()) sb.append("。用户要求：").append(goal.strip());
        sb.append("\n\n");
        if (!claims.isEmpty()) {
            sb.append("核心观点（括号里是证据句段）：\n");
            for (Claim c : claims) {
                sb.append(c.getSeq()).append(". ").append(c.getText());
                if (c.getQualifier() != null && !c.getQualifier().isBlank()) sb.append("（限定：").append(c.getQualifier()).append('）');
                String ev = c.getEvidence().stream().filter(e -> e.getVisualKey() == null)
                        .map(ClipProcessor::range).collect(Collectors.joining(", "));
                if (!ev.isEmpty()) sb.append(" [").append(ev).append(']');
                sb.append('\n');
            }
            sb.append('\n');
        }
        if (!offTopic.isEmpty()) {
            sb.append("非核心片段（不要选）：\n");
            for (OffTopicDto o : offTopic) {
                sb.append(o.from().equals(o.to()) ? o.from() : o.from() + "-" + o.to())
                        .append(' ').append(o.kind()).append(' ').append(o.reason() == null ? "" : o.reason()).append('\n');
            }
            sb.append('\n');
        }
        sb.append("逐字稿（每行一个完整句子单元）：\n");
        for (int[] u : ClipPlanValidator.units(segments)) {
            TranscriptSegment first = segments.get(u[0]);
            TranscriptSegment last = segments.get(u[1]);
            sb.append(u[0] == u[1] ? first.getSegKey() : first.getSegKey() + "-" + last.getSegKey())
                    .append(" [").append(clock(first.getStartMs())).append(' ')
                    .append(String.format(java.util.Locale.ROOT, "%.1fs", (last.getEndMs() - first.getStartMs()) / 1000.0))
                    .append("] ");
            for (int k = u[0]; k <= u[1]; k++) sb.append(segments.get(k).getText());
            sb.append('\n');
        }
        return sb.toString();
    }

    /** All segment keys covered by from..to ranges (evidence of claims, off-topic parts). */
    static java.util.Set<String> keysIn(List<TranscriptSegment> segments, List<String[]> ranges) {
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (String[] r : ranges) {
            boolean inside = false;
            for (TranscriptSegment s : segments) {
                if (s.getSegKey().equals(r[0])) inside = true;
                if (inside) keys.add(s.getSegKey());
                if (s.getSegKey().equals(r[1])) break;
            }
        }
        return keys;
    }

    private static String range(EvidenceRange e) {
        return e.getFromKey().equals(e.getToKey()) ? e.getFromKey() : e.getFromKey() + "-" + e.getToKey();
    }

    private static String clock(long ms) {
        return String.format("%02d:%02d", ms / 60_000, ms / 1000 % 60);
    }
}
