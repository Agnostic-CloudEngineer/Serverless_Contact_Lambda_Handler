# Serverless Contact Lambda Handler

This project demonstrates the implementation of a serverless architecture on AWS Cloud.
To provision resources for this project on AWS, use the cloudformation template 'ServerlessContact.yaml' 

You can run the template with the following command:

After making changes to add the sender and receiver emails, package the project by running:

````
mvn clean package
````

Copy the generated jar file to your S3 bucket with a similar command as:

````
 aws s3 cp .\ServerlessContactApp-1.0-SNAPSHOT.jar s3://<BUCKET_NAME>/contactsLambdaApp.jar
````
Then run the following command to create the resources for the project, replace the <BUCKET_NAME> with your S3 bucket name
````
aws cloudformation create-stack \
 --stack-name ServerlessContactApp \
 --template-body file://ServerlessContact.yaml \
 --capabilities CAPABILITY_IAM \
 --parameters \
 ParameterKey=LambdaHandler,ParameterValue=org.cy.example.handler.ContactHandler \
 ParameterKey=S3BucketName,ParameterValue=<BUCKET_NAME> \
 ParameterKey=S3Key,ParameterValue=contactsLambdaApp.jar \
 --profile <Profile with privilege to provision AWS resources>
````





