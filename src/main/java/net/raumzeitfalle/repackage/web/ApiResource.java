package net.raumzeitfalle.repackage.web;

import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.jboss.resteasy.reactive.RestForm;
import org.jboss.resteasy.reactive.multipart.FileUpload;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;
import net.raumzeitfalle.repackage.build.Job;
import net.raumzeitfalle.repackage.build.Job.Artifact;
import net.raumzeitfalle.repackage.build.JobHistory;
import net.raumzeitfalle.repackage.build.JobLog;
import net.raumzeitfalle.repackage.build.MaintenanceModeException;
import net.raumzeitfalle.repackage.build.PackagingService;
import net.raumzeitfalle.repackage.config.FileNames;
import net.raumzeitfalle.repackage.config.InstallerConfig;
import net.raumzeitfalle.repackage.config.Payload;
import net.raumzeitfalle.repackage.config.Problem;

import io.quarkus.security.identity.SecurityIdentity;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@jakarta.ws.rs.Path("/api")
@Produces(MediaType.APPLICATION_JSON)
public class ApiResource {

    /** The part of the multipart request with the configuration as JSON. All other parts are files it refers to. */
    private static final String CONFIG_KEY = "config";

    public record Problems(List<Problem> problems, boolean maintenanceMode) {
    }

    public record JobCreated(String id) {
    }

    /**
     * @param next the index for the next request, to get only the lines that were added since
     * @param filesDeleted whether only the log is left of the job
     */
    public record JobState(Job.Status status, boolean finished, List<JobLog.Line> lines, int next,
            List<Artifact> artifacts, boolean filesDeleted) {
    }

    private final PackagingService packaging;
    private final JsonMapper json;
    private final SecurityIdentity identity;

    ApiResource(PackagingService packaging, JsonMapper json, SecurityIdentity identity) {
        this.packaging = packaging;
        this.json = json;
        this.identity = identity;
    }

    /**
     * Lets the front end find mistakes before it uploads anything.
     *
     * @param uploadSize the size of all files that will be uploaded
     */
    @POST
    @jakarta.ws.rs.Path("/validate")
    @Consumes(MediaType.APPLICATION_JSON)
    public Problems validate(InstallerConfig config, @QueryParam("goal") @DefaultValue("INSTALLER") Job.Goal goal,
            @QueryParam("uploadSize") long uploadSize) {
        Payload payload = Payload.of(config);
        List<Problem> problems = new ArrayList<>(
                packaging.validate(goal, config, payload, !config.zip().entries().isEmpty()));
        packaging.spaceProblem(payload, uploadSize).ifPresent(text -> problems.add(new Problem("server", text)));
        boolean maintenanceMode = packaging.maintenanceMode();
        if (maintenanceMode) {
            problems.add(new Problem("server", MaintenanceModeException.MESSAGE));
        }
        return new Problems(problems, maintenanceMode);
    }

    /** The file for "Save configuration". This is possible at any time, so it accepts an incomplete configuration. */
    @POST
    @jakarta.ws.rs.Path("/configuration")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response configuration(InstallerConfig config) {
        return Response.ok(json.writerWithDefaultPrettyPrinter().writeValueAsBytes(config))
                .header(HttpHeaders.CONTENT_DISPOSITION, attachment(FileNames.configuration(config))).build();
    }

    @POST
    @jakarta.ws.rs.Path("/jobs")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public JobCreated build(@RestForm(FileUpload.ALL) List<FileUpload> uploads) throws IOException {
        return submit(Job.Goal.INSTALLER, uploads);
    }

    /** Creates a job as well, its result is a ZIP file with everything that is needed to build the installer by hand. */
    @POST
    @jakarta.ws.rs.Path("/bundles")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public JobCreated bundle(@RestForm(FileUpload.ALL) List<FileUpload> uploads) throws IOException {
        return submit(Job.Goal.BUNDLE, uploads);
    }

    private JobCreated submit(Job.Goal goal, List<FileUpload> uploads) throws IOException {
        InstallerConfig config = null;
        Map<String, Path> files = new HashMap<>();
        for (FileUpload upload : uploads) {
            if (upload.name().equals(CONFIG_KEY)) {
                config = parse(upload.uploadedFile());
            } else {
                files.put(upload.name(), upload.uploadedFile());
            }
        }
        if (config == null) {
            throw new BadRequestException("The part \"" + CONFIG_KEY + "\" is missing");
        }
        return new JobCreated(packaging.submit(goal, config, files, user()).id());
    }

    private String user() {
        return identity.getPrincipal().getName();
    }

    /** The jobs of the user who sends the request, the newest one first. */
    @GET
    @jakarta.ws.rs.Path("/jobs")
    public List<Job.Summary> jobs() throws IOException {
        // Nobody knows whose jobs those from older versions are, so only administrators see them.
        return packaging.jobs(user(), identity.hasRole(Roles.ADMINISTRATOR));
    }

    @GET
    @jakarta.ws.rs.Path("/jobs/{id}")
    public JobState state(@PathParam("id") String id, @QueryParam("from") int from) {
        Optional<Job> existing = packaging.job(id);
        if (existing.isEmpty()) {
            JobHistory.Entry ended = packaging.endedJob(id).orElseThrow(NotFoundException::new);
            List<JobLog.Line> lines = ended.lines();
            return new JobState(ended.status(), true, lines.subList(Math.clamp(from, 0, lines.size()), lines.size()),
                    lines.size(), List.of(), true);
        }
        Job job = existing.get();
        // The status has to be read first: a finished job does not get any more lines.
        Job.Status status = job.status();
        List<JobLog.Line> lines = job.log().linesFrom(from);
        return new JobState(status, status.finished(), lines, Math.max(from, 0) + lines.size(), job.artifacts(),
                status.finished() && Files.notExists(job.directory()));
    }

    /** Stops a job and deletes what it has created. It may finish before that, so this is only a request. */
    @POST
    @jakarta.ws.rs.Path("/jobs/{id}/cancel")
    public void cancel(@PathParam("id") String id) {
        packaging.cancel(job(id));
    }

    /** Starts a cancelled job again, without another upload. */
    @POST
    @jakarta.ws.rs.Path("/jobs/{id}/restart")
    public void restart(@PathParam("id") String id) throws IOException {
        if (!packaging.restart(job(id))) {
            throw new ClientErrorException(Response.Status.CONFLICT);
        }
    }

    @ServerExceptionMapper
    Response maintenanceMode(MaintenanceModeException e) {
        return Response.status(Response.Status.SERVICE_UNAVAILABLE).type(MediaType.TEXT_PLAIN).entity(e.getMessage())
                .build();
    }

    @GET
    @jakarta.ws.rs.Path("/jobs/{id}/files/{file}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response download(@PathParam("id") String id, @PathParam("file") String file) {
        Job job = job(id);
        Artifact artifact = job.artifacts().stream().filter(a -> a.file().equals(file)).findFirst()
                .orElseThrow(NotFoundException::new);
        File content = job.directory().resolve(artifact.file()).toFile();
        return Response.ok(content).header(HttpHeaders.CONTENT_DISPOSITION, attachment(artifact.downloadName()))
                .build();
    }

    private Job job(String id) {
        return packaging.job(id).orElseThrow(NotFoundException::new);
    }

    private InstallerConfig parse(Path file) {
        try {
            return json.readValue(file.toFile(), InstallerConfig.class);
        } catch (JacksonException e) {
            throw new BadRequestException("The configuration is not valid: " + e.getOriginalMessage(), e);
        }
    }

    private static String attachment(String name) {
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return "attachment; filename=\"" + name.replaceAll("[^A-Za-z0-9._-]", "_") + "\"; filename*=UTF-8''" + encoded;
    }
}
