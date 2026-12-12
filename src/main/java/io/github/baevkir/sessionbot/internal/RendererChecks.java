package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.render.ParameterRenderer;
import io.github.baevkir.sessionbot.render.ScreenParameterRenderer;

/** Startup checks of the renderer types a method's parameters name, so a wrong one fails startup. */
final class RendererChecks {

    private RendererChecks() {
    }

    static void check(String commandId, MethodDescriptor method) {
        for (var parameter : method.getAnswerParameters()) {
            var type = parameter.getRendererType();
            boolean rendererType = ParameterRenderer.class.isAssignableFrom(type)
                || ScreenParameterRenderer.class.isAssignableFrom(type);
            if (!rendererType) {
                throw new IllegalStateException("Command '" + commandId + "', method " + method.getMethod().getName()
                    + ": parameter '" + parameter.getName() + "' names " + type.getName() + " in @Rendering(type), "
                    + "which is neither a ParameterRenderer nor a ScreenParameterRenderer");
            }
        }
    }
}
