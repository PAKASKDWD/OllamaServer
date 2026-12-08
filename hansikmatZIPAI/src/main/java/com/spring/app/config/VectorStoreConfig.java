package com.spring.app.config;

import javax.sql.DataSource;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

@Configuration
public class VectorStoreConfig {

    @Bean
    public VectorStore vectorStore(@Qualifier("dataSource_3") DataSource postgresDataSource, 
            					   EmbeddingModel embeddingModel) {
    	
    	// Datasource_postgresql_Configuration.java 에 DataSource 빈이름을 dataSource_3 으로 지정해두었음. 
    	
    	// EmbeddingModel embeddingModel : Spring AI에서 제공하는 임베딩 모델 객체
    	/* 
    	   Spring AI에서 임베딩 모델에 해당하는 의존성과 설정이 올바르게 구성되어 있다면 (application.yml 에 등록 및 시스템변수 에 등록)
 	       EmbeddingModel 객체는 Spring AI의 Auto Configuration(자동 구성) 기능에 의해 Spring Bean으로 자동 등록되므로 DI(의존성 주입)를 통해 사용할 수 있습니다. 
 	    */
    	
        JdbcTemplate jdbcTemplate = new JdbcTemplate(postgresDataSource);
        // Spring AI의 PgVectorStore가 PostgreSQL에 SQL문을 실행할 수 있도록 JdbcTemplate 객체를 생성합니다.
        
        return PgVectorStore
                .builder(jdbcTemplate, embeddingModel)
                .dimensions(1024)
                .distanceType(PgVectorStore.PgDistanceType.COSINE_DISTANCE)
                .indexType(PgVectorStore.PgIndexType.HNSW)
                .initializeSchema(true)
                .schemaName("public")
                .vectorTableName("recipe_jung_vector")
                .build();
        /*  "hotel_vector" 은 챗봇에 필요한 데이터 정보가 들어갈 테이블명임.
            우리는 연습으로 호텔에 관한 챗봇을 만들 예정이므로, hotel_vector 라고 했음.
            진행중인 프로젝트에 걸맞는 테이블명을 적도록 해야함. 
         */
    }
    
    
    // PostgreSQL 전용 JdbcClient Bean 생성
    @Bean(name = "jdbcClient_postgresql")
    public JdbcClient jdbcClient_postgresql(@Qualifier("dataSource_3") DataSource postgresDataSource) {

        return JdbcClient.create(postgresDataSource);
    }


	
}
