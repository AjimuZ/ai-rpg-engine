package org.rpgengine.inference.slots;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.rpgengine.inference.BackendCheck;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.ImageGenerationPort;
import org.rpgengine.inference.ModelAllowlist;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.catalog.CatalogEntry;
import org.rpgengine.inference.catalog.ModelCatalog;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * {@link BackendProbe} that answers from the task port and the image ports the installation runs. It
 * sends no work: it reads the port's non-sensitive status of a text backend, or asks an image backend
 * which models it has, so it is bounded and cannot spend quota.
 *
 * <p>A backend without an adapter in this process is {@code UNREACHABLE} with
 * {@code adapter-not-installed}. For an installed backend the verdict is its adapter's state; a ready
 * one is {@code FAILED} with {@code model-not-approved} when the owner's allowlist for that backend
 * does not list the exact pair, or {@code FAILED} with {@code model-not-listed} when the backend
 * enumerates its models and its current list lacks the model. A ready verdict therefore means the
 * adapter is usable (signed in, or the model server listed its models), the pair is not excluded and,
 * where the backend lists models, the model is listed: it does not prove the account or server can
 * run that model, which only a task proves.
 *
 * <p>An image backend answers through {@link ImageGenerationPort#check}. The packaged worker lists file
 * names while a slot may hold a catalog ID, which the worker also accepts, so a name it does not list is
 * asked again as the weights file of the catalog entry with that ID.
 */
@Component
public class RuntimeBackendProbe implements BackendProbe {
    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final String NOT_LISTED = "model-not-listed";
    private final Supplier<NarrationTaskPort> port;
    private final ModelAllowlist allowlist;
    private final Supplier<List<ImageGenerationPort>> images;
    private final ModelCatalog catalog;

    /**
     * The ports are looked up on each probe, not injected: the text adapter depends on the profile
     * resolver, which reads the slot settings, which own this probe, so holding a port here would be a
     * startup cycle.
     *
     * @param port provider of the installation's task port
     * @param allowlist the owner's approved pairs
     * @param images provider of the installed image backends, possibly none
     */
    @Autowired
    public RuntimeBackendProbe(ObjectProvider<NarrationTaskPort> port, ModelAllowlist allowlist,
            ObjectProvider<ImageGenerationPort> images) {
        this(port::getObject, allowlist, () -> images.orderedStream().toList(), ModelCatalog.bundled());
    }

    RuntimeBackendProbe(Supplier<NarrationTaskPort> port, ModelAllowlist allowlist) {
        this(port, allowlist, List::of, ModelCatalog.bundled());
    }

    RuntimeBackendProbe(Supplier<NarrationTaskPort> port, ModelAllowlist allowlist,
            Supplier<List<ImageGenerationPort>> images, ModelCatalog catalog) {
        this.port = Objects.requireNonNull(port, "port");
        this.allowlist = Objects.requireNonNull(allowlist, "allowlist");
        this.images = Objects.requireNonNull(images, "images");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
    }

    @Override
    public Outcome probe(String backend, EffectiveSettings settings) {
        Optional<ImageGenerationPort> image = images.get().stream().filter(one -> one.backend().equals(backend)).findFirst();
        return image.isPresent() ? probe(image.get(), settings.model()) : probeText(backend, settings);
    }

    /** An installed image backend that cannot answer without generating is reported usable, as a text one that lists nothing. */
    private Outcome probe(ImageGenerationPort image, String model) {
        BackendCheck answer = image.check(model).orElseGet(BackendCheck::ready);
        if (NOT_LISTED.equals(answer.code())) {
            Optional<String> file = weights(model);
            if (file.isPresent()) {
                answer = image.check(file.get()).orElse(answer);
            }
        }
        return switch (answer.state()) {
            case READY -> Outcome.ready();
            case FAILED -> Outcome.failed(answer.code());
            case UNREACHABLE -> Outcome.unreachable(answer.code());
        };
    }

    /** @return the weights file of the image entry with this catalog ID; every entry has exactly one */
    private Optional<String> weights(String id) {
        return catalog.entry(id).filter(entry -> entry.kind() == CatalogEntry.Kind.IMAGE)
                .flatMap(entry -> entry.files().stream().filter(file -> file.role().equals("weights")).findFirst())
                .map(CatalogEntry.ModelFile::name);
    }

    private Outcome probeText(String backend, EffectiveSettings settings) {
        Optional<RuntimeStatus> installed = port.get().statusOf(backend);
        if (installed.isEmpty()) {
            return Outcome.unreachable("adapter-not-installed");
        }
        RuntimeStatus status = installed.get();
        return switch (status.state()) {
            case READY -> {
                if (allowlist.configured(backend) && !allowlist.permits(backend, settings)) {
                    yield Outcome.failed("model-not-approved");
                }
                // The local router names models by file stem, so an ID copied from the catalog can be
                // absent from its list; tasks would end slot-unsupported, and the probe says so first.
                yield port.get().listsModel(backend, settings.model()).orElse(true) ? Outcome.ready()
                        : Outcome.failed(NOT_LISTED);
            }
            case STARTING -> Outcome.unreachable("runtime-starting");
            case DISABLED -> Outcome.unreachable("adapter-not-installed");
            case UNAVAILABLE -> Outcome.unreachable(status.reasonCode() != null
                    && CODE.matcher(status.reasonCode()).matches() ? status.reasonCode() : "runtime-unavailable");
            case STOPPING, STOPPED -> Outcome.unreachable("runtime-stopped");
        };
    }
}
