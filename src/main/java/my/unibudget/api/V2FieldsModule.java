package my.unibudget.api;

import java.util.List;
import my.unibudget.config.FinancialModel;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.SerializationConfig;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.BeanPropertyWriter;
import tools.jackson.databind.ser.ValueSerializerModifier;

/** Removes {@link V2Field} properties from every response while the financial model is v1. */
@Configuration
public class V2FieldsModule {

    @Bean
    JsonMapperBuilderCustomizer v2FieldsCustomizer(FinancialModel model) {
        return builder -> builder.addModule(module(model));
    }

    public static SimpleModule module(FinancialModel model) {
        SimpleModule module = new SimpleModule("unibudget-v2-fields");
        if (!model.showsNewFields()) {
            module.setSerializerModifier(new ValueSerializerModifier() {
                @Override
                public List<BeanPropertyWriter> changeProperties(SerializationConfig config,
                        BeanDescription.Supplier beanDesc, List<BeanPropertyWriter> properties) {
                    return properties.stream().filter(p -> p.getAnnotation(V2Field.class) == null).toList();
                }
            });
        }
        return module;
    }
}
