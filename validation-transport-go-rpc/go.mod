module io.reconcile/validation-transport-go-rpc

go 1.23

require (
	golang.org/x/net v0.34.0 // indirect
	golang.org/x/sys v0.29.0 // indirect
	golang.org/x/text v0.21.0 // indirect
	google.golang.org/genproto/googleapis/rpc v0.0.0-20250115164207-1a7da9e5054f // indirect
)

require (
	github.com/apache/thrift v0.22.0
	google.golang.org/grpc v1.71.3
	google.golang.org/protobuf v1.36.4
	io.reconcile/validation-sdk-go v0.0.0
)

replace io.reconcile/validation-sdk-go => ../validation-sdk-go

require github.com/go-zookeeper/zk v1.0.4
