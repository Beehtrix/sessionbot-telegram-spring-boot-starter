package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.render.ParameterRenderer;
import io.github.baevkir.sessionbot.render.ScreenParameterRenderer;
import org.springframework.context.ApplicationContext;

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
        for (var form : method.getForms()) {
            for (var field : form.components()) {
                if (ScreenParameterRenderer.class.isAssignableFrom(field.getRendererType())) {
                    throw screenField(commandId, method, form, field, field.getRendererType().getName());
                }
            }
        }
    }

    /** A form field's renderer named by a bean that is a screen renderer, read without creating the bean. */
    static void checkFormBeans(String commandId, MethodDescriptor method, ApplicationContext applicationContext) {
        for (var form : method.getForms()) {
            for (var field : form.components()) {
                var name = field.getRenderer();
                if (field.getRendererType() != ParameterRenderer.class || !applicationContext.containsBean(name)) {
                    continue;
                }
                var type = applicationContext.getType(name);
                if (type != null && ScreenParameterRenderer.class.isAssignableFrom(type)) {
                    throw screenField(commandId, method, form, field, "bean '" + name + "'");
                }
            }
        }
    }

    private static IllegalStateException screenField(String commandId, MethodDescriptor method, ParameterRecord form,
                                                     ParameterDescriptor field, String renderer) {
        return new IllegalStateException("Command '" + commandId + "', method " + method.getMethod().getName()
            + ": the form field '" + field.getName() + "' of " + form.type().getSimpleName() + " names the "
            + "ScreenParameterRenderer " + renderer + "; a form shows each field in its own message, so give it a "
            + "ParameterRenderer");
    }
}
