package com.openvideoclipper.rest;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openvideoclipper.entity.BrandKit;
import com.openvideoclipper.entity.ClipSuggestion;
import com.openvideoclipper.entity.JobAsset;
import com.openvideoclipper.entity.RenderRecord;
import com.openvideoclipper.entity.VideoJob;
import com.openvideoclipper.processing.JobExecutionManager;
import com.openvideoclipper.service.AiStudioService;
import com.openvideoclipper.service.StudioService;
import com.openvideoclipper.service.SubtitleImportService;
import com.openvideoclipper.service.VideoService;
import com.openvideoclipper.service.YtDlpImportService;
import com.openvideoclipper.service.studio.AutoReframe;
import com.openvideoclipper.service.studio.FaceTrackService;
import com.openvideoclipper.service.studio.RenderService;
import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.RestForm;
import org.jboss.resteasy.reactive.multipart.FileUpload;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.warn;
import static com.openvideoclipper.utils.LogUtil.error;

/**
 * Studio API + wrapped Studio host route.
 * Both the wrapped Clipmint editor (Track W) and native render/studio UI (Track N)
 * read and write the same edit-config JSON through these endpoints.
 */
@Path("/")
public class StudioController {

    @Inject
    StudioService studioService;

    @Inject
    VideoService videoService;

    @Inject
    RenderService renderService;

    @Inject
    FaceTrackService faceTrackService;

    @Inject
    AiStudioService aiStudioService;

    @Inject
    YtDlpImportService ytDlpImportService;

    @Inject
    SubtitleImportService subtitleImportService;

    @Inject
    JobExecutionManager executionManager;

    @Inject
    @Location("studioHost.html")
    Template studioHost;

    @Inject
    @Location("studioNative.html")
    Template studioNative;

    private final ObjectMapper mapper = new ObjectMapper();

    // ─── Wrapped Studio host page ──────────────────────────

    @GET
    @Path("job/{id}/studio")
    @Produces(MediaType.TEXT_HTML)
    public Response studioPage(@PathParam("id") UUID id, @QueryParam("clip") String clip) {
        VideoJob job = videoService.getJob(id);
        if (job == null) {
            return Response.status(Response.Status.NOT_FOUND)
                .type(MediaType.TEXT_HTML).entity("<h1>Not Found</h1>").build();
        }
        String src = "/studio/index.html?job=" + id;
        if (clip != null && !clip.isBlank()) {
            src += "&clip=" + java.net.URLEncoder.encode(clip.trim(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String html = studioHost
            .data("pageTitle", "Studio - " + job.getOriginalFilename())
            .data("job", job)
            .data("jobId", id.toString())
            .data("studioSrc", src)
            .render();
        return Response.ok(html).type(MediaType.TEXT_HTML).build();
    }

    // ─── Boot JSON ─────────────────────────────────────────

    @GET
    @Path("api/jobs/{id}/studio")
    @Produces(MediaType.APPLICATION_JSON)
    public Response studioBoot(@PathParam("id") UUID id) {
        try {
            Map<String, Object> boot = studioService.buildBootJson(id);
            return Response.ok(boot).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            error("[StudioController] Boot JSON failed for job " + id + ": " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Failed to build studio data")).build();
        }
    }

    @POST
    @Path("api/jobs/{id}/suggestions")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response createSuggestion(@PathParam("id") UUID id, String body) {
        try {
            Map<String, Object> req = parseBody(body);
            double start = toD(req.get("start"));
            double end = toD(req.get("end"));
            String title = str(req.get("title"));
            Map<String, Object> created = studioService.createSuggestion(id, start, end, title);
            return Response.ok(created).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            error("[StudioController] Creating manual suggestion failed: " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Failed to create clip")).build();
        }
    }

    // ─── Edit config ───────────────────────────────────────

    @PUT
    @Path("api/jobs/{id}/suggestions/{sid}/edit")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response saveEditConfig(@PathParam("id") UUID id, @PathParam("sid") UUID sid, String body) {
        try {
            return Response.ok(studioService.saveEditConfig(id, sid, body)).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            error("[StudioController] Saving edit config failed for job " + id + " suggestion " + sid
                + ": " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Failed to save edit config")).build();
        }
    }

    // ─── Assets ────────────────────────────────────────────

    @POST
    @Path("api/jobs/{id}/assets")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadAsset(@PathParam("id") UUID id,
                                @RestForm("file") FileUpload file,
                                @RestForm("kind") String kind) {
        if (file == null || file.filePath() == null || file.fileName() == null || file.fileName().isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "No file selected")).build();
        }
        if (videoService.getJob(id) == null) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", "Job not found")).build();
        }
        try {
            long size;
            try (InputStream in = Files.newInputStream(file.filePath())) {
                size = Files.size(file.filePath());
                JobAsset asset = studioService.storeAsset(id, kind, file.fileName(), file.contentType(), in, size);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", asset.getId().toString());
                m.put("kind", asset.getKind());
                m.put("filename", asset.getFilename());
                m.put("mime", asset.getMime());
                m.put("size", asset.getSize());
                m.put("duration", asset.getDurationSeconds());
                m.put("url", "/api/jobs/" + id + "/assets/" + asset.getId());
                return Response.ok(m).build();
            }
        } catch (Exception e) {
            error("[StudioController] Asset upload failed for job " + id + ": " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Asset upload failed")).build();
        }
    }

    @GET
    @Path("api/jobs/{id}/assets")
    @Produces(MediaType.APPLICATION_JSON)
    public List<Map<String, Object>> listAssets(@PathParam("id") UUID id) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (JobAsset a : studioService.assets(id)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.getId().toString());
            m.put("kind", a.getKind());
            m.put("filename", a.getFilename());
            m.put("mime", a.getMime());
            m.put("size", a.getSize());
            m.put("duration", a.getDurationSeconds());
            m.put("url", "/api/jobs/" + id + "/assets/" + a.getId());
            out.add(m);
        }
        return out;
    }

    @GET
    @Path("api/jobs/{id}/assets/{aid}")
    public Response serveAsset(@PathParam("id") UUID id, @PathParam("aid") UUID aid,
                               @jakarta.ws.rs.core.Context HttpHeaders headers) {
        JobAsset asset = studioService.findAsset(id, aid);
        if (asset == null || asset.getStoredPath() == null) return Response.status(404).build();
        java.nio.file.Path file = java.nio.file.Paths.get(asset.getStoredPath());
        if (!Files.exists(file)) return Response.status(404).build();
        String mime = asset.getMime() != null && !asset.getMime().isBlank()
            ? asset.getMime() : guessMime(asset.getFilename());
        return serveFileWithRanges(file, mime, "inline", headers.getHeaderString("Range"));
    }

    @DELETE
    @Path("api/jobs/{id}/assets/{aid}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteAsset(@PathParam("id") UUID id, @PathParam("aid") UUID aid) {
        boolean ok = studioService.deleteAsset(id, aid);
        return ok ? Response.ok(Map.of("success", true)).build()
                  : Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", "Asset not found")).build();
    }

    // ─── Brand kits ────────────────────────────────────────

    @GET
    @Path("api/brand-kits")
    @Produces(MediaType.APPLICATION_JSON)
    public List<Map<String, Object>> brandKits() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (BrandKit b : studioService.brandKits()) {
            out.add(studioService.brandKitJsonPublic(b));
        }
        return out;
    }

    @POST
    @Path("api/brand-kits")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response createBrandKit(String body) {
        try {
            Map<String, Object> req = parseBody(body);
            String name = str(req.get("name"));
            String logoAssetId = str(req.get("logoAssetId"));
            Map<String, Object> cfg = asMap(req.get("config"));
            BrandKit kit = studioService.saveBrandKit(null, name, logoAssetId, cfg);
            return Response.ok(studioService.brandKitJsonPublic(kit)).build();
        } catch (Exception e) {
            error("[StudioController] Creating brand kit failed: " + e.getMessage(), e);
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "Invalid brand kit payload")).build();
        }
    }

    @PUT
    @Path("api/brand-kits/{kid}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateBrandKit(@PathParam("kid") UUID kid, String body) {
        try {
            Map<String, Object> req = parseBody(body);
            String name = str(req.get("name"));
            Map<String, Object> cfg = asMap(req.get("config"));
            BrandKit kit = studioService.saveBrandKit(kid, name, str(req.get("logoAssetId")), cfg);
            return Response.ok(studioService.brandKitJsonPublic(kit)).build();
        } catch (Exception e) {
            error("[StudioController] Updating brand kit failed: " + e.getMessage(), e);
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "Invalid brand kit payload")).build();
        }
    }

    @DELETE
    @Path("api/brand-kits/{kid}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteBrandKit(@PathParam("kid") UUID kid) {
        boolean ok = studioService.deleteBrandKit(kid);
        return ok ? Response.ok(Map.of("success", true)).build()
                  : Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", "Brand kit not found")).build();
    }

    @POST
    @Path("api/brand-kits/logo")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadBrandLogo(@RestForm("file") FileUpload file) {
        if (file == null || file.filePath() == null || file.fileName() == null || file.fileName().isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "No file selected")).build();
        }
        try (InputStream in = Files.newInputStream(file.filePath())) {
            String logoId = studioService.storeBrandLogo(file.fileName(), in);
            return Response.ok(Map.of(
                "logoAssetId", logoId,
                "url", "/api/brand-kits/logo/" + logoId
            )).build();
        } catch (Exception e) {
            error("[StudioController] Brand logo upload failed: " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Logo upload failed")).build();
        }
    }

    @GET
    @Path("api/brand-kits/logo/{logoId}")
    public Response serveBrandLogo(@PathParam("logoId") String logoId) {
        java.nio.file.Path p = studioService.findBrandLogo(logoId);
        if (p == null) return Response.status(404).build();
        try {
            return Response.ok(Files.newInputStream(p))
                .header("Content-Type", guessMime(p.getFileName().toString()))
                .header("Content-Length", Files.size(p))
                .build();
        } catch (IOException e) {
            error("[StudioController] Serving brand logo failed: " + e.getMessage(), e);
            return Response.serverError().build();
        }
    }

    // ─── Native render engine endpoints ────────────────────

    @POST
    @Path("api/jobs/{id}/suggestions/{sid}/render")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response startRender(@PathParam("id") UUID id, @PathParam("sid") UUID sid, String body) {
        try {
            Map<String, Object> options = parseBody(body);
            Map<String, Object> result = renderService.startRender(id, sid, options);
            return Response.ok(result).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            error("[StudioController] Starting render failed for job " + id + ": " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Failed to start render")).build();
        }
    }

    @GET
    @Path("api/jobs/{id}/renders")
    @Produces(MediaType.APPLICATION_JSON)
    public List<Map<String, Object>> listRenders(@PathParam("id") UUID id) {
        return renderService.listRenders(id);
    }

    @GET
    @Path("api/renders/{rid}/status")
    @Produces(MediaType.APPLICATION_JSON)
    public Response renderStatus(@PathParam("rid") UUID rid) {
        Map<String, Object> status = renderService.renderStatus(rid);
        if (status == null) return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", "Render not found")).build();
        return Response.ok(status).build();
    }

    @GET
    @Path("api/renders/{rid}/download")
    public Response downloadRender(@PathParam("rid") UUID rid,
                                   @jakarta.ws.rs.core.Context HttpHeaders headers) {
        RenderRecord rec = renderService.findRenderDetached(rid);
        if (rec == null || rec.getOutputPath() == null) return Response.status(404).build();
        java.nio.file.Path file = java.nio.file.Paths.get(rec.getOutputPath());
        if (!Files.exists(file)) return Response.status(404).build();
        String ext = rec.getFormat() == null ? "mp4" : rec.getFormat();
        String mime = "webm".equalsIgnoreCase(ext) ? "video/webm" : "video/mp4";
        return serveFileWithRanges(file, mime,
            "attachment; filename=\"clip-render." + ext + "\"", headers.getHeaderString("Range"));
    }

    @GET
    @Path("api/renders/{rid}/srt")
    @Produces("text/plain")
    public Response downloadRenderSrt(@PathParam("rid") UUID rid) {
        RenderRecord rec = renderService.findRenderDetached(rid);
        if (rec == null || rec.getSrtPath() == null) return Response.status(404).build();
        java.nio.file.Path file = java.nio.file.Paths.get(rec.getSrtPath());
        if (!Files.exists(file)) return Response.status(404).build();
        try {
            return Response.ok(Files.readString(file))
                .header("Content-Type", "text/plain; charset=utf-8")
                .header("Content-Disposition", "attachment; filename=\"captions.srt\"")
                .build();
        } catch (IOException e) {
            error("[StudioController] Reading SRT failed: " + e.getMessage(), e);
            return Response.serverError().build();
        }
    }

    @GET
    @Path("api/renders/{rid}/cover")
    public Response renderCover(@PathParam("rid") UUID rid) {
        RenderRecord rec = renderService.findRenderDetached(rid);
        if (rec == null || rec.getCoverPath() == null) return Response.status(404).build();
        java.nio.file.Path file = java.nio.file.Paths.get(rec.getCoverPath());
        if (!Files.exists(file)) return Response.status(404).build();
        try {
            return Response.ok(Files.newInputStream(file))
                .header("Content-Type", "image/png")
                .header("Content-Length", Files.size(file))
                .build();
        } catch (IOException e) {
            error("[StudioController] Serving cover failed: " + e.getMessage(), e);
            return Response.serverError().build();
        }
    }

    // ─── AI studio endpoints (local LLM only) ──────────────

    @POST
    @Path("api/jobs/{id}/suggestions/{sid}/coach")
    @Produces(MediaType.APPLICATION_JSON)
    public Response coach(@PathParam("id") UUID id, @PathParam("sid") UUID sid) {
        try {
            return Response.ok(aiStudioService.coach(id, sid)).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            error("[StudioController] AI coach failed for job " + id + " suggestion " + sid + ": " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "AI coach failed")).build();
        }
    }

    @POST
    @Path("api/jobs/{id}/suggestions/{sid}/translate")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response translate(@PathParam("id") UUID id, @PathParam("sid") UUID sid, String body) {
        try {
            Map<String, Object> req = parseBody(body);
            String lang = str(req.get("lang"));
            return Response.ok(aiStudioService.translate(id, sid, lang)).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            error("[StudioController] Translate failed for job " + id + " suggestion " + sid + ": " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Translation failed")).build();
        }
    }

    @DELETE
    @Path("api/jobs/{id}/suggestions/{sid}/translate")
    @Produces(MediaType.APPLICATION_JSON)
    public Response restoreTranslation(@PathParam("id") UUID id, @PathParam("sid") UUID sid) {
        try {
            return Response.ok(aiStudioService.translate(id, sid, "original")).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            error("[StudioController] Restore translation failed: " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Restore failed")).build();
        }
    }

    @POST
    @Path("api/jobs/{id}/suggestions/{sid}/restyle")
    @Produces(MediaType.APPLICATION_JSON)
    public Response restyle(@PathParam("id") UUID id, @PathParam("sid") UUID sid) {
        try {
            return Response.ok(aiStudioService.restyle(id, sid)).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            error("[StudioController] Restyle failed: " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Restyle failed")).build();
        }
    }

    @POST
    @Path("api/jobs/{id}/reanalyze")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response reanalyze(@PathParam("id") UUID id, String body) {
        try {
            Map<String, Object> req = parseBody(body);
            String focus = str(req.get("focus"));
            if (focus == null || focus.isBlank()) focus = str(req.get("prompt"));
            Map<String, Object> options = new LinkedHashMap<>();
            if (req.get("minLen") != null) options.put("minLen", req.get("minLen"));
            if (req.get("maxLen") != null) options.put("maxLen", req.get("maxLen"));
            if (req.get("count") != null) options.put("count", req.get("count"));
            if (req.get("genre") != null) options.put("genre", req.get("genre"));
            if (req.get("focus") != null) options.put("focus", req.get("focus"));
            if (req.get("prompt") != null) options.put("focus", req.get("prompt"));
            options.put("avoidShown", req.get("avoidShown") == null || Boolean.parseBoolean(String.valueOf(req.get("avoidShown"))));
            videoService.reanalyzeVideo(id, focus, options);
            return Response.ok(Map.of("success", true, "status", "ANALYZING")).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            error("[StudioController] Reanalyze failed for job " + id + ": " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Re-analysis failed")).build();
        }
    }

    @POST
    @Path("api/jobs/{id}/regenerate")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response regenerate(@PathParam("id") UUID id, String body) {
        try {
            Map<String, Object> req = parseBody(body);
            req.putIfAbsent("avoidShown", true);
            return reanalyze(id, mapper.writeValueAsString(req));
        } catch (Exception e) {
            error("[StudioController] Regenerate failed: " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Regenerate failed")).build();
        }
    }

    // ─── Face/webcam tracking info (auto-reframe + split layout) ─────────

    @GET
    @Path("api/jobs/{id}/tracking")
    @Produces(MediaType.APPLICATION_JSON)
    public Response trackingInfo(@PathParam("id") UUID id, @QueryParam("preview") String preview) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", "Job not found")).build();
        if (job.getFilePath() == null || job.getFilePath().isBlank()
                || !Files.exists(java.nio.file.Paths.get(job.getFilePath()))) {
            return Response.ok(Map.of("source", "unavailable", "samples", List.of(), "webcamBox", Map.of())).build();
        }
        boolean previewOnly = "1".equals(preview) || "true".equalsIgnoreCase(preview);
        FaceTrackService.TrackResult result = previewOnly
            ? faceTrackService.cached(id)
            : faceTrackService.track(id, java.nio.file.Paths.get(job.getFilePath()));
        if (result == null) result = FaceTrackService.TrackResult.empty("not_cached");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", result.source());
        out.put("sampleCount", result.samples().size());
        // Send a compact preview subset for the UI
        List<Map<String, Object>> samples = new ArrayList<>();
        int step = Math.max(1, result.samples().size() / 80);
        for (int i = 0; i < result.samples().size(); i += step) {
            FaceTrackService.Sample s = result.samples().get(i);
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("t", s.t());
            sm.put("x", s.x());
            sm.put("y", s.y());
            sm.put("confidence", s.confidence());
            samples.add(sm);
        }
        out.put("samples", samples);
        Map<String, Object> wb = new LinkedHashMap<>();
        if (result.webcamBox() != null) {
            wb.put("x", result.webcamBox().x());
            wb.put("y", result.webcamBox().y());
            wb.put("w", result.webcamBox().w());
            wb.put("h", result.webcamBox().h());
        }
        out.put("webcamBox", wb);
        // Suggested split boxes from tracking (two-speaker / webcam / face)
        com.openvideoclipper.service.studio.StudioEditConfig cfg = new com.openvideoclipper.service.studio.StudioEditConfig();
        AutoReframe.SplitBoxes boxes = AutoReframe.splitBoxes(result, cfg);
        out.put("splitBoxes", Map.of(
            "source", boxes.source(),
            "cam", Map.of("x", boxes.cam().x(), "y", boxes.cam().y(), "w", boxes.cam().w(), "h", boxes.cam().h()),
            "game", Map.of("x", boxes.game().x(), "y", boxes.game().y(), "w", boxes.game().w(), "h", boxes.game().h())
        ));
        return Response.ok(out).build();
    }

    // ─── Inputs: yt-dlp link import + subtitle import ──────

    @POST
    @Path("api/import/link")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response importLink(@FormParam("url") String url, @FormParam("quality") String quality) {
        try {
            Map<String, Object> state = ytDlpImportService.startImport(url, quality);
            return Response.ok(state).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            error("[StudioController] Link import start failed: " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Could not start link import")).build();
        }
    }

    @GET
    @Path("api/import/link/{importId}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response importLinkStatus(@PathParam("importId") String importId) {
        Map<String, Object> state = ytDlpImportService.status(importId);
        if (state == null) return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", "Import not found")).build();
        return Response.ok(state).build();
    }

    @POST
    @Path("api/jobs/{id}/subtitles")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response importSubtitles(@PathParam("id") UUID id, @RestForm("file") FileUpload file) {
        if (file == null || file.filePath() == null || file.fileName() == null || file.fileName().isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "No subtitle file selected")).build();
        }
        if (videoService.getJob(id) == null) {
            return Response.status(Response.Status.NOT_FOUND).entity(Map.of("error", "Job not found")).build();
        }
        try (InputStream in = Files.newInputStream(file.filePath())) {
            executionManager.cancelActive(id);
            int cues = subtitleImportService.importSubtitles(id, file.fileName(), in);
            return Response.ok(Map.of(
                "success", true,
                "cues", cues,
                "status", "TRANSCRIPTION_REVIEW"
            )).build();
        } catch (IllegalArgumentException e) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", e.getMessage())).build();
        } catch (Exception e) {
            error("[StudioController] Subtitle import failed for job " + id + ": " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error", "Subtitle import failed")).build();
        }
    }

    // ─── Native studio page ────────────────────────────────

    @GET
    @Path("job/{id}/studio/native")
    @Produces(MediaType.TEXT_HTML)
    public Response studioNativePage(@PathParam("id") UUID id, @QueryParam("clip") String clip) {
        VideoJob job = videoService.getJob(id);
        if (job == null) {
            return Response.status(Response.Status.NOT_FOUND)
                .type(MediaType.TEXT_HTML).entity("<h1>Not Found</h1>").build();
        }
        String html = studioNative
            .data("pageTitle", "Studio - " + job.getOriginalFilename())
            .data("job", job)
            .data("jobId", id.toString())
            .data("clipId", clip == null ? "" : clip.trim())
            .render();
        return Response.ok(html).type(MediaType.TEXT_HTML).build();
    }

    // ─── Helpers ───────────────────────────────────────────

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseBody(String body) throws Exception {
        if (body == null || body.isBlank()) return new LinkedHashMap<>();
        return mapper.readValue(body, new TypeReference<Map<String, Object>>() {});
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static double toD(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try { return Double.parseDouble(s.trim()); } catch (NumberFormatException ignored) { return 0; }
        }
        return 0;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object v) {
        if (v instanceof Map<?, ?> m) return (Map<String, Object>) m;
        return new LinkedHashMap<>();
    }

    private static String guessMime(String name) {
        if (name == null) return "application/octet-stream";
        String n = name.toLowerCase();
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".m4a")) return "audio/mp4";
        if (n.endsWith(".ogg")) return "audio/ogg";
        if (n.endsWith(".woff2")) return "font/woff2";
        if (n.endsWith(".svg")) return "image/svg+xml";
        return "application/octet-stream";
    }

    private Response serveFileWithRanges(java.nio.file.Path file, String contentType, String disposition, String rangeHeader) {
        try {
            long fileSize = Files.size(file);
            long start = 0;
            long end = fileSize - 1;
            boolean partial = false;
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                String spec = rangeHeader.substring(6).split(",")[0].trim();
                String[] parts = spec.split("-", -1);
                try {
                    if (parts.length == 2 && !parts[0].isEmpty()) {
                        start = Long.parseLong(parts[0]);
                        if (!parts[1].isEmpty()) end = Long.parseLong(parts[1]);
                        if (end >= fileSize) end = fileSize - 1;
                        if (start < 0 || start >= fileSize || end < start) {
                            return Response.status(416).header("Content-Range", "bytes */" + fileSize).build();
                        }
                        partial = true;
                    }
                } catch (NumberFormatException nfe) {
                    warn("[StudioController] Ignoring malformed Range header: " + rangeHeader);
                }
            }
            final long fStart = start;
            final long fLength = end - start + 1;
            jakarta.ws.rs.core.StreamingOutput stream = output -> {
                try (InputStream in = Files.newInputStream(file)) {
                    long toSkip = fStart;
                    while (toSkip > 0) {
                        long skipped = in.skip(toSkip);
                        if (skipped <= 0) toSkip--;
                        else toSkip -= skipped;
                    }
                    byte[] buf = new byte[8192];
                    long remaining = fLength;
                    while (remaining > 0) {
                        int r = in.read(buf, 0, (int) Math.min(buf.length, remaining));
                        if (r < 0) break;
                        output.write(buf, 0, r);
                        remaining -= r;
                    }
                } catch (IOException e) {
                    warn("[StudioController] Stream ended early for " + file.getFileName() + ": " + e.getMessage());
                }
            };
            var b = partial ? Response.status(206) : Response.ok();
            b.header("Content-Type", contentType)
                .header("Accept-Ranges", "bytes")
                .header("Content-Length", fLength);
            if (partial) b.header("Content-Range", "bytes " + start + "-" + end + "/" + fileSize);
            if (disposition != null) b.header("Content-Disposition", disposition);
            return b.entity(stream).build();
        } catch (IOException e) {
            error("[StudioController] Failed to serve " + file + ": " + e.getMessage(), e);
            return Response.serverError().build();
        }
    }
}
