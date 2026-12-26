# -- Stage 1: Backend build --
FROM maven:3.9-eclipse-temurin-17 AS backend-builder
WORKDIR /build/backend
COPY backend/pom.xml .
RUN mvn -B -q dependency:go-offline || true
COPY backend/src ./src
RUN mvn -B -q clean package -DskipTests && cp target/zhipai-aps-*.jar /build/app.jar

# -- Stage 2: Frontend build --
FROM node:20-alpine AS frontend-builder
WORKDIR /build/frontend
COPY frontend/package.json frontend/package-lock.json* ./
RUN npm install --legacy-peer-deps
COPY frontend/ .
RUN npx vite build

# -- Stage 3: Runtime (JDK 17 + Nginx, zero external DB required) --
FROM eclipse-temurin:17-alpine
RUN apk add --no-cache nginx curl tzdata && \
    cp /usr/share/zoneinfo/Asia/Shanghai /etc/localtime && \
    echo "Asia/Shanghai" > /etc/timezone

COPY --from=backend-builder /build/app.jar /app/app.jar
COPY --from=frontend-builder /build/frontend/dist /usr/share/nginx/html

RUN printf 'server {\n\
    listen 80;\n\
    server_name _;\n\
    root /usr/share/nginx/html;\n\
    index index.html;\n\
    client_max_body_size 16m;\n\
    location /api/ {\n\
        proxy_pass http://127.0.0.1:8080/api/;\n\
        proxy_set_header Host $host;\n\
        proxy_set_header X-Real-IP $remote_addr;\n\
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;\n\
        proxy_set_header X-Forwarded-Proto $scheme;\n\
        proxy_read_timeout 120s;\n\
    }\n\
    location / { try_files $uri $uri/ /index.html; }\n\
}\n' > /etc/nginx/http.d/default.conf

RUN printf '#!/bin/sh\nset -e\nnginx\nexec java ${JAVA_OPTS:--Xmx512m} -jar /app/app.jar\n' > /entrypoint.sh && \
    chmod +x /entrypoint.sh

EXPOSE 80
ENTRYPOINT ["/entrypoint.sh"]
